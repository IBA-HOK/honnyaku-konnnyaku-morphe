extension {
    name = "extensions/extension.mpe"
}

android {
    namespace = "jp.hkm.bridge"

    // Package the translation runtime in the IME's own DEX, not a second APK.
    sourceSets.getByName("main").java.srcDir(rootProject.file("../companion/src/main/java"))
    compileSdk = 35
    buildToolsVersion = "36.0.0"
}
