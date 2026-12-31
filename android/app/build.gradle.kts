plugins {
    id("com.android.application")
}

android {
    namespace = "com.mylifehelpers.widget"
    compileSdk = 35
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.mylifehelpers.widget"
        minSdk = 31
        targetSdk = 35
        versionCode = 16
        versionName = "2.10.0"

        // Same public web config as public/app.js; access is guarded by login and database rules.
        buildConfigField("String", "API_KEY", "\"AIzaSyAbK97QU1v2D2Nnp4lCGaVQcSZKOFdngqg\"")
        buildConfigField("String", "AUTH_URL", "\"https://identitytoolkit.googleapis.com\"")
        buildConfigField("String", "TOKEN_URL", "\"https://securetoken.googleapis.com\"")
        buildConfigField("String", "DB_URL", "\"https://my-life-helpers-default-rtdb.firebaseio.com\"")
        buildConfigField("String", "DB_PARAMS", "\"\"")
        buildConfigField("String", "WEB_URL", "\"https://my-life-helpers.web.app\"")
        manifestPlaceholders["cleartext"] = "false"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Personal, sideloaded app: signed with this computer's debug key.
            signingConfig = signingConfigs.getByName("debug")
        }
        // Talks to local Firebase emulators (hosting 5055, auth 9199, database 9100) after `adb reverse` of ports 5055, 9100 and 9199.
        create("local") {
            initWith(getByName("release"))
            applicationIdSuffix = ".local"
            buildConfigField("String", "AUTH_URL", "\"http://127.0.0.1:9199/identitytoolkit.googleapis.com\"")
            buildConfigField("String", "TOKEN_URL", "\"http://127.0.0.1:9199/securetoken.googleapis.com\"")
            buildConfigField("String", "DB_URL", "\"http://127.0.0.1:9100\"")
            buildConfigField("String", "DB_PARAMS", "\"&ns=my-life-helpers-default-rtdb\"")
            buildConfigField("String", "WEB_URL", "\"http://127.0.0.1:5055\"")
            manifestPlaceholders["cleartext"] = "true"
        }
    }

    buildFeatures { buildConfig = true }
    testBuildType = "release"
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // Android has its own, but not in unit tests
}
