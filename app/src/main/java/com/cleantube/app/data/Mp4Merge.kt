package com.cleantube.app.data

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Joins a picture-only and a sound-only fragmented MP4 (what YouTube sends) into one normal MP4.
 * The compressed data is copied in large blocks, not frame by frame through the system's MediaMuxer,
 * so the time taken is about that of copying the files.
 * Anything it does not understand ends in an [IOException]; the caller then falls back to MediaMuxer.
 */
object Mp4Merge {

    fun merge(video: File, audio: File, out: File, onProgress: (Float) -> Unit = {}) {
        RandomAccessFile(video, "r").use { v ->
            RandomAccessFile(audio, "r").use { a ->
                val tracks = listOf(read(v.channel), read(a.channel))
                RandomAccessFile(out, "rw").use { o -> write(tracks, o.channel, onProgress) }
            }
        }
    }

    private class Ints {
        var a = IntArray(1024)
        var n = 0
        fun add(v: Int) {
            if (n == a.size) a = a.copyOf(n * 2)
            a[n++] = v
        }
    }

    /** Samples that lie next to each other in the source and stay together in the output. */
    private class Chunk(val offset: Long, var length: Long, var count: Int, val time: Long) {
        var outOffset = 0L
    }

    private class Track(val source: FileChannel, val mvhd: ByteArray, val trak: ByteArray, val timescale: Long) {
        val durations = Ints()
        val sizes = Ints()
        val shifts = Ints()
        val sync = Ints()
        val chunks = ArrayList<Chunk>()
        var duration = 0L
    }

    // ------------------------------------------------------------- reading

    private class Box(val type: String, val start: Int, val body: Int, val end: Int)

    private fun boxes(b: ByteArray, from: Int, to: Int): List<Box> {
        val list = ArrayList<Box>()
        var p = from
        while (p + 8 <= to) {
            var size = int(b, p).toLong() and 0xffffffffL
            var head = 8
            if (size == 1L) { size = long(b, p + 8); head = 16 } else if (size == 0L) size = (to - p).toLong()
            if (size < head || p + size > to) throw IOException("Damaged MP4 box.")
            list.add(Box(String(b, p + 4, 4, Charsets.ISO_8859_1), p, p + head, (p + size).toInt()))
            p += size.toInt()
        }
        return list
    }

    private fun int(b: ByteArray, p: Int) = ByteBuffer.wrap(b, p, 4).int
    private fun long(b: ByteArray, p: Int) = ByteBuffer.wrap(b, p, 8).long

    private fun List<Box>.find(type: String) = firstOrNull { it.type == type }
    private fun List<Box>.need(type: String) = find(type) ?: throw IOException("MP4 box '$type' is missing.")

    private fun bytes(ch: FileChannel, at: Long, n: Int): ByteArray {
        val buf = ByteBuffer.allocate(n)
        while (buf.hasRemaining()) if (ch.read(buf, at + buf.position()) < 0) throw IOException("File is cut short.")
        return buf.array()
    }

    private class Defaults(var duration: Int = 0, var size: Int = 0, var flags: Int = 0)

    private fun read(ch: FileChannel): Track {
        var track: Track? = null
        val trex = Defaults()
        var at = 0L
        val length = ch.size()
        while (at + 8 <= length) {
            val head = bytes(ch, at, minOf(16L, length - at).toInt())
            var size = int(head, 0).toLong() and 0xffffffffL
            if (size == 1L) size = long(head, 8) else if (size == 0L) size = length - at
            if (size < 8 || at + size > length) throw IOException("File is cut short.")
            when (String(head, 4, 4, Charsets.ISO_8859_1)) {
                "moov" -> track = readMoov(ch, bytes(ch, at, size.toInt()), trex)
                "moof" -> readMoof(track ?: throw IOException("Fragment before header."), bytes(ch, at, size.toInt()), at, trex)
            }
            at += size
        }
        val t = track ?: throw IOException("No MP4 header.")
        if (t.sizes.n == 0) throw IOException("Not a fragmented MP4.")
        return t
    }

    private fun readMoov(ch: FileChannel, b: ByteArray, trex: Defaults): Track {
        val top = boxes(b, 0, b.size).need("moov")
        val inside = boxes(b, top.body, top.end)
        if (inside.count { it.type == "trak" } != 1) throw IOException("Expected one track per file.")
        val trak = inside.need("trak")
        inside.find("mvex")?.let { mvex ->
            boxes(b, mvex.body, mvex.end).find("trex")?.let {
                trex.duration = int(b, it.body + 12)
                trex.size = int(b, it.body + 16)
                trex.flags = int(b, it.body + 20)
            }
        }
        val mdia = boxes(b, trak.body, trak.end).need("mdia")
        val mdhd = boxes(b, mdia.body, mdia.end).need("mdhd")
        val timescale = int(b, mdhd.body + if (b[mdhd.body].toInt() == 1) 20 else 12).toLong() and 0xffffffffL
        val mvhd = inside.need("mvhd")
        if (timescale <= 0) throw IOException("Bad time scale.")
        return Track(ch, b.copyOfRange(mvhd.start, mvhd.end), b.copyOfRange(trak.start, trak.end), timescale)
    }

    private fun readMoof(t: Track, b: ByteArray, moofAt: Long, trex: Defaults) {
        val moof = boxes(b, 0, b.size).need("moof")
        for (traf in boxes(b, moof.body, moof.end).filter { it.type == "traf" }) {
            val inside = boxes(b, traf.body, traf.end)
            val tfhd = inside.need("tfhd")
            val hf = int(b, tfhd.body) and 0xffffff
            var p = tfhd.body + 8
            var base = moofAt
            val d = Defaults(trex.duration, trex.size, trex.flags)
            if (hf and 0x1 != 0) { base = long(b, p); p += 8 }
            if (hf and 0x2 != 0) p += 4
            if (hf and 0x8 != 0) { d.duration = int(b, p); p += 4 }
            if (hf and 0x10 != 0) { d.size = int(b, p); p += 4 }
            if (hf and 0x20 != 0) d.flags = int(b, p)

            inside.find("tfdt")?.let {
                val time = if (b[it.body].toInt() == 1) long(b, it.body + 4) else int(b, it.body + 4).toLong() and 0xffffffffL
                // a gap between fragments is given to the sample before it, so picture and sound stay in step
                val gap = time - t.duration
                if (gap > 0 && t.durations.n > 0 && gap < Int.MAX_VALUE / 2) {
                    t.durations.a[t.durations.n - 1] += gap.toInt()
                    t.duration = time
                }
            }

            var data = base
            for (trun in inside.filter { it.type == "trun" }) {
                val version = b[trun.body].toInt()
                val f = int(b, trun.body) and 0xffffff
                val count = int(b, trun.body + 4)
                var q = trun.body + 8
                if (f and 0x1 != 0) { data = base + int(b, q); q += 4 }
                var firstFlags: Int? = null
                if (f and 0x4 != 0) { firstFlags = int(b, q); q += 4 }
                var chunk: Chunk? = null
                for (i in 0 until count) {
                    var duration = d.duration
                    var size = d.size
                    var flags = if (i == 0) firstFlags ?: d.flags else d.flags
                    var shift = 0
                    if (f and 0x100 != 0) { duration = int(b, q); q += 4 }
                    if (f and 0x200 != 0) { size = int(b, q); q += 4 }
                    if (f and 0x400 != 0) { flags = int(b, q); q += 4 }
                    if (f and 0x800 != 0) { shift = int(b, q); q += 4 }
                    if (version == 0 && shift < 0) throw IOException("Bad picture time.")
                    if (size <= 0) throw IOException("Bad sample size.")
                    // at most about half a second of one track in a row, so players need not jump around the file
                    val c = chunk?.takeIf { t.duration - it.time < t.timescale / 2 }
                        ?: Chunk(data, 0, 0, t.duration).also { chunk = it; t.chunks.add(it) }
                    c.length += size
                    c.count++
                    t.durations.add(duration)
                    t.sizes.add(size)
                    t.shifts.add(shift)
                    if (flags and 0x10000 == 0) t.sync.add(t.sizes.n)
                    t.duration += duration
                    data += size
                }
            }
        }
    }

    // ------------------------------------------------------------- writing

    private fun write(tracks: List<Track>, out: FileChannel, onProgress: (Float) -> Unit) {
        out.truncate(0)
        val ftyp = box("ftyp") { writeBytes("isom"); writeInt(512); writeBytes("isomiso2avc1mp41") }
        put(out, ftyp)
        val mdatAt = out.position()
        put(out, ByteArray(16)) // the size of the data is filled in at the end

        val all = tracks.flatMap { t -> t.chunks.map { t to it } }.sortedBy { (t, c) -> c.time.toDouble() / t.timescale }
        val total = all.sumOf { it.second.length }.coerceAtLeast(1)
        var copied = 0L
        var reported = 0L
        for ((t, c) in all) {
            c.outOffset = out.position()
            var done = 0L
            while (done < c.length) {
                val n = t.source.transferTo(c.offset + done, c.length - done, out)
                if (n <= 0) throw IOException("File is cut short.")
                done += n
            }
            copied += c.length
            if (copied - reported >= total / 100) {
                reported = copied
                onProgress(copied.toFloat() / total)
            }
        }
        val mdatSize = out.position() - mdatAt
        val header = ByteBuffer.allocate(16).putInt(1).put("mdat".toByteArray()).putLong(mdatSize)
        header.flip()
        while (header.hasRemaining()) out.write(header, mdatAt + header.position())

        // movie time scale of the picture file
        val mvhd = tracks[0].mvhd.copyOf()
        val v1 = mvhd[8].toInt() == 1
        val movieScale = int(mvhd, if (v1) 28 else 20).toLong() and 0xffffffffL
        fun inMovie(t: Track) = (t.duration.toDouble() / t.timescale * movieScale).toLong()
        setDuration(mvhd, if (v1) 32 else 24, v1, tracks.maxOf { inMovie(it) })
        ByteBuffer.wrap(mvhd).putInt(mvhd.size - 4, tracks.size + 1) // next track id
        put(out, box("moov") {
            write(mvhd)
            tracks.forEachIndexed { i, t -> write(trak(t, i + 1, inMovie(t))) }
        })
    }

    private fun put(out: FileChannel, b: ByteArray) {
        val buf = ByteBuffer.wrap(b)
        while (buf.hasRemaining()) out.write(buf)
    }

    private fun box(type: String, body: DataOutputStream.() -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).body()
        val out = ByteBuffer.allocate(bytes.size() + 8)
        out.putInt(bytes.size() + 8).put(type.toByteArray(Charsets.ISO_8859_1)).put(bytes.toByteArray())
        return out.array()
    }

    private fun setDuration(box: ByteArray, at: Int, wide: Boolean, value: Long) {
        val b = ByteBuffer.wrap(box)
        if (wide) b.putLong(at, value) else b.putInt(at, value.coerceAtMost(0xffffffffL).toInt())
    }

    /** The source track with its own description kept and the sample tables rebuilt for the new file. */
    private fun trak(t: Track, id: Int, movieDuration: Long): ByteArray {
        val b = t.trak
        fun copy(x: Box) = b.copyOfRange(x.start, x.end)
        fun rebuild(x: Box, change: (Box) -> ByteArray?): ByteArray = box(x.type) {
            boxes(b, x.body, x.end).forEach { child -> change(child)?.let { write(it) } }
        }
        return rebuild(boxes(b, 0, b.size).need("trak")) { a ->
            when (a.type) {
                "tkhd" -> copy(a).also {
                    val wide = it[8].toInt() == 1
                    ByteBuffer.wrap(it).putInt(if (wide) 28 else 20, id)
                    setDuration(it, if (wide) 36 else 28, wide, movieDuration)
                }
                "edts" -> editList(b, a, movieDuration)
                "mdia" -> rebuild(a) { m ->
                    when (m.type) {
                        "mdhd" -> copy(m).also {
                            val wide = it[8].toInt() == 1
                            setDuration(it, if (wide) 32 else 24, wide, t.duration)
                        }
                        "minf" -> rebuild(m) { n -> if (n.type == "stbl") stbl(t, b, n) else copy(n) }
                        else -> copy(m)
                    }
                }
                else -> copy(a)
            }
        }
    }

    /** Keeps the start offset of the source (a fragmented file leaves the length at 0, which a normal file may not). */
    private fun editList(b: ByteArray, edts: Box, duration: Long): ByteArray? {
        val elst = boxes(b, edts.body, edts.end).find("elst") ?: return null
        if (int(b, elst.body + 4) != 1) return null
        val wide = b[elst.body].toInt() == 1
        val start = if (wide) long(b, elst.body + 16) else int(b, elst.body + 12).toLong()
        if (start <= 0) return null
        val list = box("elst") {
            writeInt(1 shl 24); writeInt(1)
            writeLong(duration); writeLong(start); writeInt(0x10000)
        }
        return box("edts") { write(list) }
    }

    private fun stbl(t: Track, b: ByteArray, stbl: Box): ByteArray {
        val stsd = boxes(b, stbl.body, stbl.end).need("stsd")
        val n = t.sizes.n
        /** Writes "how many in a row have this value" pairs. */
        fun DataOutputStream.runs(values: IntArray) {
            var count = 0
            for (i in 0 until n) if (i == 0 || values[i] != values[i - 1]) count++
            writeInt(count)
            var from = 0
            for (i in 1..n) if (i == n || values[i] != values[from]) {
                writeInt(i - from); writeInt(values[from]); from = i
            }
        }
        return box("stbl") {
            write(b, stsd.start, stsd.end - stsd.start)
            write(box("stts") { writeInt(0); runs(t.durations.a) })
            if ((0 until n).any { t.shifts.a[it] != 0 }) {
                val signed = (0 until n).any { t.shifts.a[it] < 0 }
                write(box("ctts") { writeInt(if (signed) 1 shl 24 else 0); runs(t.shifts.a) })
            }
            if (t.sync.n in 1 until n) write(box("stss") {
                writeInt(0); writeInt(t.sync.n)
                for (i in 0 until t.sync.n) writeInt(t.sync.a[i])
            })
            write(box("stsc") {
                writeInt(0)
                val first = t.chunks.indices.filter { it == 0 || t.chunks[it].count != t.chunks[it - 1].count }
                writeInt(first.size)
                for (i in first) { writeInt(i + 1); writeInt(t.chunks[i].count); writeInt(1) }
            })
            write(box("stsz") {
                writeInt(0); writeInt(0); writeInt(n)
                for (i in 0 until n) writeInt(t.sizes.a[i])
            })
            write(box("co64") {
                writeInt(0); writeInt(t.chunks.size)
                t.chunks.forEach { writeLong(it.outOffset) }
            })
        }
    }
}
