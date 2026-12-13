package presage.sim

import java.nio.{ByteBuffer, ByteOrder}
import java.nio.file.{Files, Path}

/** A loadable segment, already padded with zeros from file size to memory size. */
final case class Segment(addr: Long, bytes: Array[Byte])

final case class Elf(entry: Long, segments: Seq[Segment], symbols: Map[String, Long])

/** Minimal reader for 32-bit little-endian RISC-V ELF executables. */
object Elf {
  private val PtLoad = 1
  private val ShtSymtab = 2

  def load(path: Path): Elf = {
    val raw = Files.readAllBytes(path)
    val b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
    def u32(o: Int): Long = b.getInt(o) & 0xffffffffL
    def u16(o: Int): Int = b.getShort(o) & 0xffff

    require(b.getInt(0) == 0x464c457f, s"$path is not an ELF file")
    require(raw(4) == 1, s"$path is not ELF32")
    require(raw(5) == 1, s"$path is not little-endian")
    require(u16(18) == 0xf3, s"$path is not a RISC-V executable")

    val phoff = u32(28).toInt
    val shoff = u32(32).toInt
    val phentsize = u16(42)
    val phnum = u16(44)
    val shentsize = u16(46)
    val shnum = u16(48)

    val segments = (0 until phnum).flatMap { i =>
      val h = phoff + i * phentsize
      if (u32(h) != PtLoad) None
      else {
        val offset = u32(h + 4).toInt
        val filesz = u32(h + 16).toInt
        val memsz = u32(h + 20).toInt
        val bytes = new Array[Byte](memsz)
        System.arraycopy(raw, offset, bytes, 0, filesz)
        Some(Segment(u32(h + 12), bytes))
      }
    }

    def section(i: Int) = shoff + i * shentsize
    val symbols = (0 until shnum)
      .filter(i => u32(section(i) + 4) == ShtSymtab)
      .flatMap { i =>
        val s = section(i)
        val symOff = u32(s + 16).toInt
        val symSize = u32(s + 20).toInt
        val strOff = u32(section(u32(s + 24).toInt) + 16).toInt
        (0 until symSize / 16).map { k =>
          val e = symOff + k * 16
          val start = strOff + u32(e).toInt
          val end = Iterator.from(start).find(raw(_) == 0).get
          new String(raw, start, end - start, "US-ASCII") -> u32(e + 4)
        }
      }
      .toMap

    Elf(u32(24), segments, symbols)
  }
}
