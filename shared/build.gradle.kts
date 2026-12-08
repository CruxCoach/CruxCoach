import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.sqldelight)
}

kotlin {
    androidTarget {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    // iosTarget – uncomment when ready for iOS
    // listOf(
    //     iosX64(),
    //     iosArm64(),
    //     iosSimulatorArm64()
    // ).forEach {
    //     it.binaries.framework {
    //         baseName = "shared"
    //         isStatic = true
    //     }
    // }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.datetime)
            implementation(libs.sqldelight.coroutines)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
        androidMain.dependencies {
            implementation(libs.sqldelight.android.driver)
            implementation(libs.kotlinx.coroutines.android)
            implementation(libs.sqlcipher.android)
            implementation(libs.androidx.sqlite)
        }
    }
}

android {
    namespace = "com.cruxcoach.shared"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

sqldelight {
    databases {
        create("BoardDatabase") {
            packageName.set("com.cruxcoach.db.board")
            srcDirs.setFrom("src/commonMain/sqldelight/board")
        }
        create("SecureDatabase") {
            packageName.set("com.cruxcoach.db.secure")
            srcDirs.setFrom("src/commonMain/sqldelight/secure")
        }
        // Training, body and fueling data (FEAT-066..068). Its own encrypted
        // file and schema line, so it never competes with SecureDatabase
        // migration numbers and an older app simply ignores the file.
        create("AthleteDatabase") {
            packageName.set("com.cruxcoach.db.athlete")
            srcDirs.setFrom("src/commonMain/sqldelight/athlete")
        }
        // Community preview cache (#73): rooms, messages and profiles as the relay sent them.
        // Its own encrypted file per community key; it is a cache, so a schema change deletes and
        // rebuilds it instead of migrating, and it never touches the other databases.
        create("CommunityDatabase") {
            packageName.set("com.cruxcoach.db.community")
            srcDirs.setFrom("src/commonMain/sqldelight/community")
        }
    }
}
