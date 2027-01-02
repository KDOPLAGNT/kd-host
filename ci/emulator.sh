#!/usr/bin/env bash
set -e
D=/data/local/tmp/kd
adb shell "rm -rf $D; mkdir -p $D/panel $D/tmp"
adb push runtime-x86_64.tgz $D/runtime.tgz >/dev/null
adb push panel/server.py panel/agent.py panel/software.py panel/index.html $D/panel/
adb push ci/device_test.py $D/
adb shell "cd $D && tar -xzf runtime.tgz && rm runtime.tgz"
adb shell "cd $D && U=$D/usr && J=\$(ls -d \$U/lib/jvm/*/bin/java | head -1) && \
  LD_LIBRARY_PATH=\$U/lib PYTHONHOME=\$U SSL_CERT_FILE=\$U/etc/tls/cert.pem TMPDIR=$D/tmp KD_JAVA=\$J \$U/bin/python3 device_test.py" | tee device.log
grep -q SERVER-BOOTED device.log
