# Deliberately fails test 7. Checks that a failure is reported, not
# mistaken for a pass, by both Spike and the core's testbench.
#include "test.h"

TEST_BEGIN
  li a1, 3
  CHECK(7, a1, 4)
TEST_END
