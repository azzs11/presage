package presage

import circt.stage.ChiselStage
import presage.core.{CoreConfig, PipelinedCore, SingleCycleCore, XrqUnit}

/** Writes a core as plain SystemVerilog that Yosys can read, for formal verification.
  *
  * Usage: Emit <single|pipelined|xrq-unit> <output-dir> [m] [xrq] [altops]
  */
object Emit {
  def main(args: Array[String]): Unit = {
    val (kind, dir) = (args(0), args(1))
    val opts = args.drop(2).toSet
    val cfg = CoreConfig(m = opts("m"), xrq = opts("xrq"), altops = opts("altops"))
    val gen: () => chisel3.RawModule = kind match {
      case "single"    => () => new SingleCycleCore(cfg)
      case "pipelined" => () => new PipelinedCore(cfg)
      case "xrq-unit"  => () => new XrqUnit
      case other       => sys.error(s"unknown core '$other'")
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
