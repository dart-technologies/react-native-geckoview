# Android Native Module

Kotlin implementation of GeckoView wrapper for React Native.

## Structure

```
src/main/kotlin/com/reactnative/geckoview/
├── GeckoViewPackage.kt          # Package registration
├── GeckoViewManager.kt          # View manager (Paper/Fabric)
├── GeckoViewManagerImpl.kt      # View manager implementation
├── GeckoViewModule.kt           # Native module commands
├── GeckoSessionManager.kt       # Session lifecycle
├── GeckoRuntimeManager.kt       # Singleton runtime
├── MediaDelegate.kt             # Audio focus & media
├── GeckoViewNavigationDelegate.kt
├── GeckoViewProgressDelegate.kt
├── GeckoViewPermissionDelegate.kt
├── GeckoViewPromptDelegate.kt
├── GeckoViewContentDelegate.kt
├── ContentBlockingController.kt
└── WebExtensionController.kt
```

## Building

### Debug Build
```bash
cd example/android
./gradlew :react-native-geckoview:assembleDebug
```

### Run Tests (191 tests)
```bash
./gradlew :react-native-geckoview:testDebugUnitTest
```

### Coverage Report
```bash
./gradlew :react-native-geckoview:jacocoTestReport
```

## Fabric Support

When `newArchEnabled=true`:
- CMake builds `libreact_codegen_GeckoViewSpec.so`
- Autolinking registers `GeckoViewComponentDescriptor`
- See `src/main/jni/` for native build files

## Dependencies

- GeckoView 162.0.20261214154921 (pinned in `versions.json`)
- Kotlin compiler 2.4.20 / stdlib 2.4.21
- React Native 0.88+
