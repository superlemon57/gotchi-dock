#!/bin/sh
# Runs each Pi test in its own process, in parallel. Needs python3 and openssl.
cd "$(dirname "$0")" || exit 1
export PYTHONDONTWRITEBYTECODE=1 PYTHONWARNINGS=ignore
python3 - <<'P' | xargs -P 6 -I{} sh -c 'python3 -m unittest -q {} >/tmp/gd-$$ 2>&1; r=$?; [ $r = 0 ] && echo "ok   {}" || { echo "FAIL {}"; cat /tmp/gd-$$; }; rm -f /tmp/gd-$$; exit $r'
import unittest
def walk(s):
    for t in s:
        yield from walk(t) if isinstance(t, unittest.TestSuite) else [t.id()]
print(*walk(unittest.defaultTestLoader.discover(".")), sep="\n")
P
