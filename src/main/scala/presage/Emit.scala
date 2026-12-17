package presage

import circt.stage.ChiselStage
import presage.core.{
  CoreConfig,
  IterMulDivUnit,
  IterParams,
  PipelinedCore,
  SingleCycleCore,
  XrqUnit
}

/** Writes a core as plain SystemVerilog that Yosys can read, for formal verification.
  *
  * Usage: Emit <single|pipelined|xrq-unit|iter-unit> <output-dir> [m] [xrq] [altops] [trace]
  * [norvfi] [iter=<mul>/<div>]
  *
  * iter=8/1 selects the iterative multiply/divide unit with 8 multiplier bits and 1 quotient bit
  * per cycle; iter-unit emits that unit alone. trace adds the pipelined core's trace port; norvfi
  * leaves out the RVFI port.
  *
  * Emit batch <file> writes several: one line of the arguments above per core.
  */
object Emit {
  def main(args: Array[String]): Unit = args.toSeq match {
    case Seq("batch", file) =>
      val src = scala.io.Source.fromFile(file)
      try src.getLines().map(_.trim).filter(_.nonEmpty).foreach(l => emit(l.split("\\s+").toSeq))
      finally src.close()
    case _ => emit(args.toSeq)
  }

  private def emit(args: Seq[String]): Unit = {
    val (kind, dir) = (args(0), args(1))
    val opts = args.drop(2).toSet
    val iterative = opts.collectFirst { case s"iter=$mul/$div" => IterParams(mul.toInt, div.toInt) }
    val cfg =
      CoreConfig(
        m = opts("m"),
        xrq = opts("xrq"),
        altops = opts("altops"),
        trace = opts("trace"),
        iterative = iterative,
        rvfi = !opts("norvfi")
      )
    val gen: () => chisel3.RawModule = kind match {
      case "single"    => () => new SingleCycleCore(cfg)
      case "pipelined" => () => new PipelinedCore(cfg)
      case "xrq-unit"  => () => new XrqUnit
      case "iter-unit" =>
        val p = iterative.getOrElse(sys.error("iter-unit needs iter=<mul>/<div>"))
        () => new IterMulDivUnit(p.mulBits, p.divBits, cfg.altops)
      case other => sys.error(s"unknown core '$other'")
    }
    ChiselStage.emitSystemVerilogFile(
      gen(),
      args = Array("--target-dir", dir),
      firtoolOpts = Array(
        "-disable-all-randomization",
        "-strip-debug-info",
        "--lowering-options=disallowLocalVariables,disallowPackedArrays,locationInfoStyle=none,omitVersionComment"
      )
    )
  }
}
