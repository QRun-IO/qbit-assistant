# Assistant transcript fragments

The transcript redactor receives model output in pieces. A database value can cross several pieces or occur more than once. The generated test splits a short synthetic reply into pieces of 1–20 UTF-16 units, inserts empty events and varies the text surrounding two classified values. The inputs use no provider service.

The combined replay must match the public text interleaved with the redaction tokens for each value. Each token starts in the fragment that received the first protected character. Empty events and entirely public prefix or suffix events keep their original content and position.

## Run and replay

In a JDK 21 checkout use the repository Maven wrapper with the arguments below. The extended CI job uses Maven 3.9.11, the same version as the wrapper. Use private Maven settings for QRun registry access.

```sh
mvn -B -ntp -pl qbit-assistant -am -Dtest=TranscriptRedactionTest#generatedReplayFragments -Dsurefire.failIfNoSpecifiedTests=false -Dassistant.fuzzIterations=16384 -Dassistant.fuzzSeed=20261218 test
```

The Maven job tests 4,096 cases per push, including changes proposed on trusted branches. The extended job tests 16,384 cases weekly and on version tags. Run the extended job on a minor or major release candidate before tagging. Its publishing job depends on the required checks. The default local test uses 256 cases. The reproducible seed is 20261218. The generated loop rejects iteration counts outside 1–65,536.

Replay the reported seed and iteration count on the same commit. Reduce a failing case to a synthetic regression test, triage it and resolve the failure before merging. Keep real data, prompts and credentials out of any new input. Report suspected security defects through [the private reporting process](../../SECURITY.md).
