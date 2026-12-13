package presage

import circt.stage.ChiselStage
import presage.core.{PipelinedCore, SingleCycleCore}

/** Writes a core as plain SystemVerilog that Yosys can read, for formal verification.
  *
  * Usage: Emit <single|pipelined> <output-dir>
  */
object Emit {
  def main(args: Array[String]): Unit = {
    val Array(kind, dir) = args
    val gen = kind match {
      case "single"    => () => new SingleCycleCore
      case "pipelined" => () => new PipelinedCore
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
