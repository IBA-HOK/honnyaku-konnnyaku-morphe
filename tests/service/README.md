# TranslationService host regression harness

Run the standalone suite with:

```sh
tests/service/run.sh
```

The harness compiles the real `TranslationService`, `TranslationLaneState`,
`Languages` and `ProtectedText` for the JVM. It replaces Android, `HkmPrefs`,
`LanguageSettings`, `Models` and the native `Engine` with the small stubs and
scripted mock in `android-stubs/` and `mocks/`. No Android SDK, APK, device,
model or native library is required.

The scripted `Engine` can block a decode until the service cancels or
invalidates it, which makes the scheduling checks deterministic:

- extended `mode=reply` uses its explicit language pair and ignores preferences
- a draft preempts a running receive decode; the partial result is discarded
  and the still-current receive request is rescheduled after the draft
- `mode=receive` cancellation removes only the receive lane
- `mode=draft`/`mode=reply` cancellation aborts only the draft lane
- a cancel without a mode stops both lanes

`ProtectedText` is the real implementation. Protected-name/URL segmentation is
covered by its own tests; these service tests use plain words and no protected
names.
