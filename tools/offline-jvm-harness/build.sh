#!/bin/bash
# Local harness: compiles and tests the pure-JVM modules with Kotlin 2.0.21 + the coroutines jar shipped in the compiler distribution.
# (Gradle/Maven are unreachable here; this is NOT the real build.)
set -e
R=/home/claude/w/ShareHop; V=/home/claude/v
KC=$V/k/kotlinc/bin/kotlinc; CO=$V/k/kotlinc/lib/kotlinx-coroutines-core-jvm.jar
JU=/usr/share/java/junit4.jar:/usr/share/java/hamcrest-core.jar
SMBCP="$V/out/smbj${SMBJV:-13}:$V/out/asn:$V/out/mb:/usr/share/java/slf4j-api.jar:/usr/share/java/bcprov.jar"
mkdir -p $V/o/{core,transfer,smb,coreT,transferT,smbT}
step(){ echo "### $*"; }
case "$1" in
 core)  rm -rf $V/o/core/*; $KC -nowarn -jvm-target 17 -cp $CO -d $V/o/core $(find $R/core/src/main -name '*.kt') 2>&1 | grep -vE "^warning:|PermGen" ;;
 coreT) rm -rf $V/o/coreT/*; $KC -nowarn -jvm-target 17 -cp $CO:$V/o/core:$JU -d $V/o/coreT $(find $R/core/src/test -name '*.kt') 2>&1 | grep -vE "^warning:" ;;
 transfer) rm -rf $V/o/transfer/*; $KC -nowarn -jvm-target 17 -cp $CO:$V/o/core -d $V/o/transfer $(find $R/transfer/src/main -name '*.kt') 2>&1 | grep -vE "^warning:" ;;
 transferT) rm -rf $V/o/transferT/*; $KC -nowarn -jvm-target 17 -cp $CO:$V/o/core:$V/o/transfer:$JU -d $V/o/transferT $(find $R/transfer/src/test -name '*.kt') 2>&1 | grep -vE "^warning:" ;;
 smb) rm -rf $V/o/smb/*; $KC -nowarn -jvm-target 17 -cp $CO:$V/o/core:$SMBCP -d $V/o/smb $(find $R/smb/src/main -name '*.kt') 2>&1 | grep -vE "^warning:" ;;
 smbT) rm -rf $V/o/smbT/*; $KC -nowarn -jvm-target 17 -cp $CO:$V/o/core:$V/o/transfer:$V/o/smb:$SMBCP:$JU -d $V/o/smbT $(find $R/smb/src/test -name '*.kt') 2>&1 | grep -vE "^warning:" ;;
  run) shift; export LC_ALL=C.UTF-8; KT=$V/k/kotlinc/lib/kotlin-stdlib.jar; java -cp "$KT:$CO:$V/o/core:$V/o/transfer:$V/o/smb:$V/o/coreT:$V/o/transferT:$V/o/smbT:$SMBCP:$JU" org.junit.runner.JUnitCore "$@" 2>&1 | grep -vE "^\s+at (org.junit|java.base|jdk.internal|kotlinx.coroutines|kotlin\.)" | head -${LINES_MAX:-60} ;;
esac
