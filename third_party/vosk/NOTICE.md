# Local wake phrase in Home 1.11.0

Vosk API 0.3.75, © Alpha Cephei, https://github.com/alphacep/vosk-api
and model vosk-model-small-ru-0.22, https://alphacephei.com/vosk/models
are distributed under Apache License 2.0 (included as LICENSE).

The unmodified model archive is included in wear/src/main/assets/hotword/:
46,236,750 bytes; SHA-256:
961d5ff98a17f4aa6de69864d0aa71fa5bac682301d2b5d17a3f24c5c99a46d4.
It is extracted into application-private no-backup storage only after the user enables voice activation.

JNA 5.18.1, https://github.com/java-native-access/jna, is used under its
Apache License 2.0 option. Vosk and JNA Android AARs are resolved through Maven Central.
The app preserves their native entry points when building a minified release.

These components recognize a local wake phrase. Recognition and commands after
activation continue to use the separately implemented Alice conversation service.
