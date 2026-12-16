# OpenSTA script for bench/sta.sh. Environment: LIB, NETLIST, TOP, PERIOD (ns).
read_liberty $::env(LIB)
read_verilog $::env(NETLIST)
link_design $::env(TOP)
create_clock -name clk -period $::env(PERIOD) [get_ports clock]
set_input_delay 0 -clock clk [delete_from_list [all_inputs] [get_ports clock]]
set_output_delay 0 -clock clk [all_outputs]
check_setup -verbose -unconstrained_endpoints
report_checks -path_delay max -fields {slew cap net} -digits 3
report_worst_slack -max -digits 3

# Flip-flop instances lose their names in synthesis; the net on Q keeps the
# register's name. A port is named as it is.
proc reg_name {pin} {
  if {[$pin is_top_level_port]} { return [get_full_name $pin] }
  set q [get_pins -quiet [get_full_name [$pin instance]]/Q]
  if {$q == ""} { return [get_full_name $pin] }
  return [get_full_name [get_nets -of_objects $q]]
}
set path [lindex [find_timing_paths -path_delay max] 0]
puts "path_from [reg_name [get_property $path startpoint]]"
puts "path_to [reg_name [get_property $path endpoint]]"
