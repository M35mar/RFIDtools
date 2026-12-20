// MIFARE Classic restore engine.
//
// The sequence follows MIFARE Classic Tool's "Write dump", which is known to
// work on tags whose UID differs from the dump:
//
//   1. build a key map on the *tag*: every candidate key is tried as Key A and
//      as Key B on every sector (see [MfcKeyMap]);
//   2. pre-check without writing: every sector must open, every block that
//      differs must be writable (directly or after installing the dump trailer)
//      and the trailer write key must be known. If anything is missing the
//      restore stops before the first byte;
//   3. write data blocks first, the sector trailer last. The trailer content
//      (Key A, Key B, access bits) always comes from the dump, never from the
//      key file, and it is written with the key the *current* trailer asks for
//      (Key A or Key B);
//   4. retry each write once: writing several blocks in a row occasionally
//      fails on Android for timing reasons, as MCT documents.
//
// Block 0 is never written, so the target keeps its UID and BCC. Data blocks
// whose current access condition is read-only are repaired by installing the
// dump trailer first and retrying, as before.
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.farmacia.pm3android.nfc

import java.io.IOException

class MfcRestorer(private val transport: ClassicTransport) {

    /** Set once [abort] returns true: the report is then marked as partial. */
    private var aborted = false

    private fun abortNow(abort: () -> Boolean): Boolean {
        if (!aborted && abort()) aborted = true
        return aborted
    }

    fun restore(
        dump: MfcDump,
        options: MfcRestoreOptions = MfcRestoreOptions(),
        progress: RestoreProgress? = null,
        /**
         * Checked between blocks: true stops the restore and marks the report
         * as partial. Nothing is rolled back: the blocks already written stay.
         */
        abort: () -> Boolean = { false },
    ): RestoreReport {
        val started = System.currentTimeMillis()
        checkGeometry(dump)

        // The chosen key file, the keys stored next to the dump and the
        // factory key are all candidates; none of them decides what is written.
        val candidates = MfcKeyMap.flatten(
            options.candidates,
            dump.keys?.allKeys().orEmpty(),
            listOf(MFC_DEFAULT_KEY),
        )
        val progressTotal = dump.size.sectors + dump.size.blocks
        val keyMap = MfcKeyMap.build(
            sectorCount = dump.size.sectors,
            keys = candidates,
            authenticate = { sector, key, keyA ->
                tryAuthenticate(sector, Session(key, keyA))
            },
            abort = { abortNow(abort) },
        ) { sector ->
            progress?.onProgress(sector + 1, progressTotal)
        }
        if (aborted) {
            return RestoreReport(
                dumpName = dump.name,
                tagLabel = dump.size.label,
                steps = emptyList(),
                durationMs = System.currentTimeMillis() - started,
                aborted = true,
            )
        }

        val unopened = (0 until dump.size.sectors).filter { it !in keyMap }
        if (unopened.isNotEmpty()) {
            // A partial restore is worse than no restore: nothing is written.
            throw MfcPrecheckException(unopenedSectors = unopened)
        }

        preflight(dump, keyMap)

        val steps = arrayOfNulls<StepResult>(dump.size.blocks)
        var done = 0

        fun add(step: StepResult) {
            if (steps[step.index] == null) done++
            steps[step.index] = step
            progress?.onProgress(dump.size.sectors + done, progressTotal)
        }

        try {
            for (sector in 0 until dump.size.sectors) {
                if (abortNow(abort)) break
            val keys = keyMap.getValue(sector)
            val first = MfcGeometry.firstBlockOfSector(sector)
            val count = MfcGeometry.blocksInSector(sector)
            val trailerIndex = first + count - 1
            val currentTrailer = readWithKeys(sector, trailerIndex, keys)
            val planned = planTrailer(sector, dump)
            val currentAccess = currentTrailer
                ?.copyOfRange(6, 10)
                ?.takeIf(MfcAccess::isValid)
            val plannedAccess = planned.data
                ?.copyOfRange(6, 10)
                ?.takeIf(MfcAccess::isValid)
            val access = currentAccess ?: plannedAccess ?: MfcAccess.DEFAULT

            val results = writeDataBlocks(
                first = first,
                count = count,
                dump = dump,
                access = access,
                keys = keys,
                only = null,
                add = ::add,
                abort = abort,
            )
            val repairable = results.filter {
                (it.status == StepStatus.SKIPPED && it.note == StepNote.READ_ONLY) ||
                    (it.status == StepStatus.FAILED && it.note == StepNote.KEY_B_REQUIRED)
            }

            // Installing the dump trailer is the only way to make a block
            // writable when the *current* ACL forbids it. The retry then uses
            // the keys and the ACL of the dump.
            var trailerDone = false
            if (repairable.isNotEmpty() &&
                planned.data != null &&
                !trailerAlreadySame(planned.data, currentTrailer, keys)
            ) {
                val trailerStep = writeTrailer(
                    sector = sector,
                    trailerIndex = trailerIndex,
                    planned = planned,
                    current = currentTrailer,
                    keys = keys,
                    force = true,
                )
                add(trailerStep)
                trailerDone = true

                if (trailerStep.status == StepStatus.VERIFIED) {
                    val payload = planned.data
                    writeDataBlocks(
                        first = first,
                        count = count,
                        dump = dump,
                        access = payload.copyOfRange(6, 10),
                        keys = SectorKeys(
                            payload.copyOfRange(0, 6),
                            payload.copyOfRange(10, 16),
                        ),
                        only = repairable.map { it.index }.toSet(),
                        add = ::add,
                        abort = abort,
                    )
                }
            }

            if (!trailerDone) {
                add(
                    writeTrailer(
                        sector = sector,
                        trailerIndex = trailerIndex,
                        planned = planned,
                        current = currentTrailer,
                        keys = keys,
                        force = false,
                    ),
                )
            }
            }
        } catch (unusable: TagUnusableException) {
            val completed = steps.filterNotNull().sortedBy { it.index }
            if (completed.isNotEmpty() && unusable.partialReport == null) {
                throw TagUnusableException(
                    message = unusable.message ?: "tag lost",
                    cause = unusable.cause ?: unusable,
                    partialReport = RestoreReport(
                        dumpName = dump.name,
                        tagLabel = dump.size.label,
                        steps = completed,
                        durationMs = System.currentTimeMillis() - started,
                        aborted = true,
                    ),
                )
            }
            throw unusable
        }

        return RestoreReport(
            dumpName = dump.name,
            tagLabel = dump.size.label,
            steps = steps.filterNotNull().sortedBy { it.index },
            durationMs = System.currentTimeMillis() - started,
            aborted = aborted,
        )
    }

    // -----------------------------------------------------------------------
    // Pre-check
    // -----------------------------------------------------------------------

    private fun checkGeometry(dump: MfcDump) {
        val sectors = transport.sectorCount
        val sameSectors = sectors == dump.size.sectors
        val sameLayout = sameSectors && (0 until sectors).all { sector ->
            transport.blockCount(sector) == MfcGeometry.blocksInSector(sector)
        }
        if (!sameLayout) {
            throw MfcPrecheckException(dumpSize = dump.size, tagSectors = sectors)
        }
    }

    /**
     * Reads the tags without writing and verifies that every block which
     * differs from the dump can be written. A block that is already identical
     * is not a problem, even when its access condition is read-only.
     */
    private fun preflight(dump: MfcDump, keyMap: Map<Int, SectorKeys>) {
        val missing = mutableListOf<MfcMissingKey>()

        for (sector in 0 until dump.size.sectors) {
            val keys = keyMap[sector] ?: continue
            val first = MfcGeometry.firstBlockOfSector(sector)
            val count = MfcGeometry.blocksInSector(sector)
            val trailerIndex = first + count - 1
            val current = readWithKeys(sector, trailerIndex, keys)
            if (current == null) {
                // A sector that cannot even show its trailer cannot be checked.
                missing += MfcMissingKey(sector, block = null, keyB = false)
                continue
            }
            val currentAccess = current
                .copyOfRange(6, 10)
                .takeIf(MfcAccess::isValid)
            val planned = planTrailer(sector, dump)
            val plannedAccess = planned.data
                ?.copyOfRange(6, 10)
                ?.takeIf(MfcAccess::isValid)
            val plannedKeys = planned.data?.let { payload ->
                SectorKeys(payload.copyOfRange(0, 6), payload.copyOfRange(10, 16))
            }
            val trailerNeedsWrite = planned.data != null &&
                !trailerAlreadySame(planned.data, current, keys)
            val trailerSession = if (trailerNeedsWrite) {
                trailerSession(keys, currentAccess)
            } else {
                null
            }
            if (trailerNeedsWrite && trailerSession == null) {
                val requirement = currentAccess?.let(MfcAccess::trailerWriteRequirement)
                missing += MfcMissingKey(
                    sector = sector,
                    block = null,
                    keyB = requirement == MfcKeyRequirement.B,
                )
            }

            // Repair through the dump trailer is possible only when the trailer
            // itself can be rewritten; rewriting an identical one changes
            // nothing, so it does not count.
            val canRepair = trailerNeedsWrite && trailerSession != null &&
                plannedKeys != null && plannedAccess != null

            for (offset in 0 until count - 1) {
                val block = first + offset
                if (block == 0) continue
                val payload = dump.block(block)
                val existing = readWithKeys(sector, block, keys)
                if (existing != null && existing.contentEquals(payload)) continue

                // A 4K large sector has four access groups over sixteen
                // blocks: the group index must not be computed with the
                // 4-block layout, or every data block ends up requiring the
                // trailer group's key.
                val requirement = currentAccess?.let {
                    MfcAccess.writeKeyRequirement(it, offset, count)
                } ?: MfcKeyRequirement.ANY
                if (requirement != MfcKeyRequirement.NONE &&
                    keys.sessionFor(requirement) != null
                ) {
                    continue
                }

                val repaired = canRepair &&
                    MfcAccess.writeKeyRequirement(plannedAccess, offset, count).let { retry ->
                        retry != MfcKeyRequirement.NONE &&
                            plannedKeys.sessionFor(retry) != null
                    }
                if (!repaired) {
                    val retry = plannedAccess?.let {
                        MfcAccess.writeKeyRequirement(it, offset, count)
                    }
                    missing += MfcMissingKey(
                        sector = sector,
                        block = block,
                        keyB = requirement == MfcKeyRequirement.B ||
                            retry == MfcKeyRequirement.B,
                    )
                }
            }
        }

        if (missing.isNotEmpty()) {
            throw MfcPrecheckException(missingKeys = missing)
        }
    }

    // -----------------------------------------------------------------------
    // Write pass
    // -----------------------------------------------------------------------

    private fun writeDataBlocks(
        first: Int,
        count: Int,
        dump: MfcDump,
        access: ByteArray,
        keys: SectorKeys,
        only: Set<Int>?,
        add: (StepResult) -> Unit,
        abort: () -> Boolean,
    ): List<StepResult> {
        val sector = MfcGeometry.sectorOfBlock(first)
        val results = mutableListOf<StepResult>()

        fun emit(step: StepResult) {
            results += step
            add(step)
        }

        for (offset in 0 until count - 1) {
            if (abortNow(abort)) break
            val block = first + offset
            if (only != null && block !in only) continue
            if (block == 0) {
                emit(StepResult(block, StepStatus.SKIPPED, StepNote.UID_KEPT))
                continue
            }

            val payload = dump.block(block)
            val existing = readWithKeys(sector, block, keys)
            if (existing != null && existing.contentEquals(payload)) {
                emit(StepResult(block, StepStatus.UNCHANGED))
                continue
            }

            val requirement = if (MfcAccess.isValid(access)) {
                MfcAccess.writeKeyRequirement(access, offset, count)
            } else {
                MfcKeyRequirement.ANY
            }
            if (requirement == MfcKeyRequirement.NONE) {
                emit(StepResult(block, StepStatus.SKIPPED, StepNote.READ_ONLY))
                continue
            }

            val session = keys.sessionFor(requirement)
            if (session == null) {
                emit(
                    StepResult(
                        block,
                        StepStatus.FAILED,
                        if (requirement == MfcKeyRequirement.B) {
                            StepNote.KEY_B_REQUIRED
                        } else {
                            StepNote.AUTH_FAILED
                        },
                    ),
                )
                continue
            }
            if (!tryAuthenticate(sector, session)) {
                emit(StepResult(block, StepStatus.FAILED, StepNote.AUTH_FAILED))
                continue
            }

            if (!writeWithRetry(block, payload)) {
                emit(StepResult(block, StepStatus.FAILED, StepNote.WRITE_FAILED))
                continue
            }

            // A write that cannot be read back as the dump is a failure, not
            // a success: the card may have accepted a different value, or the
            // read may have failed. Either way the restore is not complete.
            val readBack = tryRead(block)
            emit(
                when {
                    readBack == null ->
                        StepResult(block, StepStatus.FAILED, StepNote.VERIFY_FAILED)

                    readBack.contentEquals(payload) ->
                        StepResult(block, StepStatus.VERIFIED)

                    else ->
                        StepResult(block, StepStatus.FAILED, StepNote.VERIFY_FAILED)
                },
            )
        }

        return results
    }

    private fun writeTrailer(
        sector: Int,
        trailerIndex: Int,
        planned: PlannedTrailer,
        current: ByteArray?,
        keys: SectorKeys,
        /** Repair path: rewrite even when the trailer looks identical. */
        force: Boolean,
    ): StepResult {
        val payload = planned.data
            ?: return StepResult(trailerIndex, StepStatus.SKIPPED, planned.note)

        if (!force && trailerAlreadySame(payload, current, keys)) {
            return StepResult(trailerIndex, StepStatus.UNCHANGED, planned.note)
        }

        // The trailer write key comes from the tag's *current* access
        // conditions: a trailer with 011/100 only accepts Key B.
        val currentAccess = current
            ?.copyOfRange(6, 10)
            ?.takeIf(MfcAccess::isValid)
        val session = trailerSession(keys, currentAccess)
            ?: return StepResult(trailerIndex, StepStatus.FAILED, StepNote.READ_ONLY)
        if (!tryAuthenticate(sector, session)) {
            return StepResult(trailerIndex, StepStatus.FAILED, StepNote.AUTH_FAILED)
        }

        if (!writeWithRetry(trailerIndex, payload)) {
            return StepResult(trailerIndex, StepStatus.FAILED, StepNote.WRITE_FAILED)
        }

        // Always verify both the new keys AND the written access bits (bytes 6..9):
        // re-authenticating alone would miss a silently dropped ACL update when
        // the old and new Key A happen to be identical.
        val plannedKeyA = payload.copyOfRange(0, 6)
        val plannedAccess = payload.copyOfRange(6, 10)
        val plannedKeyB = payload.copyOfRange(10, 16)
        val newKeys = SectorKeys(plannedKeyA, plannedKeyB)
        val readBack = readWithKeys(sector, trailerIndex, newKeys)
        val accessMatches = readBack != null &&
            readBack.copyOfRange(6, 10).contentEquals(plannedAccess)
        val keyBMatches = when {
            readBack == null -> false
            MfcAccess.isKeyBReadable(plannedAccess) ->
                readBack.copyOfRange(10, 16).contentEquals(plannedKeyB)
            else -> tryAuthenticate(sector, Session(plannedKeyB, keyA = false))
        }
        return if (accessMatches && keyBMatches) {
            StepResult(trailerIndex, StepStatus.VERIFIED, planned.note)
        } else {
            StepResult(trailerIndex, StepStatus.FAILED, StepNote.VERIFY_FAILED)
        }
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private fun sessionsOf(keys: SectorKeys): List<Session> = buildList {
        keys.sessionForAny(preferA = true)?.let(::add)
        keys.sessionForAny(preferA = false)?.let(::add)
    }.distinctBy { it.keyA to it.key.toHex() }

    /** Reads a block with Key A and, when that does not answer, with Key B. */
    private fun readWithKeys(sector: Int, block: Int, keys: SectorKeys): ByteArray? {
        for (session in sessionsOf(keys)) {
            if (!tryAuthenticate(sector, session)) continue
            tryRead(block)?.let { return it }
        }
        return null
    }

    private fun trailerSession(keys: SectorKeys, access: ByteArray?): Session? {
        val requirement = access?.let(MfcAccess::trailerWriteRequirement)
            ?: MfcKeyRequirement.ANY
        return keys.sessionFor(requirement)
    }

    /**
     * The trailer read back from the tag masks Key A. Only the key map proves
     * whether Key A already is the planned one; Key B is readable when the
     * access conditions allow it, and a masked (all zero) Key B must not be
     * mistaken for a real one.
     */
    private fun trailerAlreadySame(
        planned: ByteArray,
        current: ByteArray?,
        keys: SectorKeys,
    ): Boolean {
        val accessSame = current != null &&
            current.copyOfRange(6, 10).contentEquals(planned.copyOfRange(6, 10))
        val keyASame = keys.keyA?.contentEquals(planned.copyOfRange(0, 6)) == true
        val keyBSame = current != null &&
            current.copyOfRange(10, 16).contentEquals(planned.copyOfRange(10, 16))
        return accessSame && keyASame && keyBSame
    }

    // A tag that was taken away is not an authentication or write error: the
    // restore has to stop instead of hammering a card that is no longer there.
    private fun tryAuthenticate(sector: Int, session: Session): Boolean = try {
        transport.authenticate(sector, session.key, session.keyA)
    } catch (unusable: TagUnusableException) {
        throw unusable
    } catch (_: IOException) {
        false
    }

    private fun tryRead(block: Int): ByteArray? = try {
        transport.readBlock(block)
    } catch (unusable: TagUnusableException) {
        throw unusable
    } catch (_: IOException) {
        null
    }

    private fun tryWrite(block: Int, payload: ByteArray): Boolean = try {
        transport.writeBlock(block, payload)
        true
    } catch (unusable: TagUnusableException) {
        throw unusable
    } catch (_: IOException) {
        false
    }

    /**
     * MCT retries every write once: consecutive writes sometimes fail on
     * Android for timing reasons even when the block is writable.
     */
    private fun writeWithRetry(block: Int, payload: ByteArray): Boolean {
        repeat(WRITE_ATTEMPTS) {
            if (tryWrite(block, payload)) return true
        }
        return false
    }

    private class PlannedTrailer(val data: ByteArray?, val note: StepNote?)

    /**
     * Trailer content from the dump: the keys stored next to the dump win over
     * the masked bytes of the trailer, and an invalid ACL is replaced with the
     * factory one. A missing key would make the sector unreachable, so the
     * trailer is left untouched instead.
     */
    private fun planTrailer(sector: Int, dump: MfcDump): PlannedTrailer {
        val data = dump.trailer(sector).copyOf()
        var note: StepNote? = null

        val keyA = dump.keys
            ?.keyAFor(sector)
            ?.takeIf { key -> key.any { it != 0.toByte() } }
            ?: data.copyOfRange(0, 6)
        val keyB = dump.keys
            ?.keyBFor(sector)
            ?.takeIf { key -> key.any { it != 0.toByte() } }
            ?: data.copyOfRange(10, 16)

        if (keyA.all { it == 0.toByte() } || keyB.all { it == 0.toByte() }) {
            return PlannedTrailer(null, StepNote.KEEP_CURRENT_KEYS)
        }

        keyA.copyInto(data, 0)
        keyB.copyInto(data, 10)

        if (!MfcAccess.isValid(data.copyOfRange(6, 10))) {
            MfcAccess.DEFAULT.copyInto(data, 6)
            note = StepNote.ACCESS_FIXED
        }
        return PlannedTrailer(data, note)
    }

    private companion object {
        /** One retry is enough; MCT does exactly the same. */
        const val WRITE_ATTEMPTS = 2
    }
}
