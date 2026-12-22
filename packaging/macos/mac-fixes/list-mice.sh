#!/bin/bash
# Lists the mice macOS sees (name, connection, vendor:product), one per line, for the TA input helper's settings window
# (wine only sees its own virtual mouse, not the real device). Written to mice.txt next to taf-input.exe.
# hidutil columns: VendorID ProductID LocationID UsagePage Usage RegistryID Transport Class Product... UserClass Built-In
/usr/bin/hidutil list --matching '{"PrimaryUsagePage":1,"PrimaryUsage":2}' 2>/dev/null | awk '
  $1 ~ /^0x/ && NF >= 11 {
    name = $9; for (i = 10; i <= NF - 2; i++) name = name " " $i
    print name " (" $7 ", " $1 ":" $2 ")"
  }' | sort -u
