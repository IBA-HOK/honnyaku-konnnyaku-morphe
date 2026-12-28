extension {
    name = "extensions/extension.mpe"
}

android {
    namespace = "jp.hkm.bridge"

    // The extension plugin defaults to the newest compile SDK. Pin this project to the SDK
    // used for the companion build so it also builds with the locally installed platform.
    compileSdk = 35
    buildToolsVersion = "36.0.0"
}
