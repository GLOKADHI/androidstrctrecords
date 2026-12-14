# StrictRecords Android Project

## Project Setup on Another PC
1. Open this folder (StrictRecords_Android) in Android Studio (Giraffe / Hedgehog / Iguana / Jellyfish / Ladybug) or IntelliJ IDEA.
2. Ensure you have:
   - JDK 11 or JDK 17 configured in Android Studio (Settings -> Build, Execution, Deployment -> Build Tools -> Gradle -> Gradle JDK).
   - Android SDK Platform 34 and Build-Tools 35.0.0 installed via SDK Manager.
3. Build the project:
   - Command line: gradlew.bat assembleDebug (Windows) or ./gradlew assembleDebug (Linux/Mac)
   - Or click **Build -> Make Project** in Android Studio.

## Included Components
- All Kotlin application source files (com.strictrecords.app.*)
- Unit and Instrumentation tests
- Android XML layouts, drawables, widgets, and strings
- Complete Gradle build scripts and Gradle wrapper (8.5)
