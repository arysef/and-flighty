"""Extract Airframe's portion of ART's text profile from a sample-only test run.

Run this on output from 'pm dump-profiles --dump-classes-and-methods' for an
unminified, non-debuggable application running on an Android 14+ test emulator.
Do not collect dumps on a personal phone. No device access is needed here.
"""
from pathlib import Path
import re
import sys


def collect(paths):
    rules = {}
    signature = re.compile(r"^([HSP]*)(Ldev/airframe/[^;\s]+;(?:->[^()\s]+\([^)\s]*\)\S+)?)$")
    for path in paths:
        for line in path.read_text(encoding="utf-8").splitlines():
            match = signature.fullmatch(line.partition("+")[0])
            if match is None:
                continue
            flags, rule = match.groups()
            # The optimized APK gets its own synthetic names during dex generation.
            if any(s in rule for s in ("$r8$", "$$ExternalSynthetic", "$$Lambda", "/wire/")):
                continue
            rules.setdefault(rule, set()).update(flags)
    for rule in sorted(rules):
        yield "".join(c for c in "HSP" if c in rules[rule]) + rule


if __name__ == "__main__":
    if len(sys.argv) < 2:
        raise SystemExit("Supply text profiles from the sample emulator.")
    result = list(collect(map(Path, sys.argv[1:])))
    if not any("Ldev/airframe/FlightsActivity;" in row for row in result):
        raise SystemExit("No Airframe startup found. Check that optimization was off for collection.")
    destination = Path(__file__).resolve().parents[1] / "app/src/main/baseline-prof.txt"
    destination.write_text("\n".join(result) + "\n", encoding="utf-8")
    print(f"Wrote {len(result)} class and method rules")
