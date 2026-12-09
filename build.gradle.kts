// 꼴은 JitPack 공식 예제(jitpack/android-example)와 같습니다: 안드로이드 라이브러리 + maven-publish.
// `./gradlew publish -PmavenOut=<폴더>`가 그 폴더에 Maven 저장소 꼴(pom·aar·sources·javadoc·체크섬·maven-metadata.xml)을 씁니다.
// Maven Central이 받는 꼴(pom의 이름·설명·주소·라이선스·개발자·scm, sources·javadoc jar)을 갖춥니다 — 서명(.asc)은 올리는 스크립트가 붙입니다.
plugins {
    id("com.android.library") version "8.11.1"
    id("org.jetbrains.kotlin.android") version "2.1.21"
    id("maven-publish")
}

group = "com.issuecat"
version = "1.5.3"

android {
    namespace = "com.issuecat"
    compileSdk = 36
    defaultConfig { minSdk = 24; consumerProguardFiles("consumer-rules.pro") }   // 앱이 R8을 켜도 행동 보내기가 이름으로 찾는 녹화를 남깁니다
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    publishing { singleVariant("release") { withSourcesJar(); withJavadocJar() } }
}

afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("release") {
                from(components["release"])
                groupId = "com.issuecat"
                artifactId = "issuecat-android"
                version = project.version.toString()
                pom {
                    name.set("Issuecat for Android")
                    description.set("Issuecat in-app inquiry window, usage tracking and replies for Android apps")
                    url.set("https://github.com/issuecat/issuecat-android")
                    licenses { license { name.set("MIT License"); url.set("https://opensource.org/licenses/MIT") } }
                    developers { developer { id.set("issuecat"); name.set("JOJI COMPANY"); url.set("https://issuecat.com") } }
                    scm {
                        url.set("https://github.com/issuecat/issuecat-android")
                        connection.set("scm:git:https://github.com/issuecat/issuecat-android.git")
                        developerConnection.set("scm:git:https://github.com/issuecat/issuecat-android.git")
                    }
                }
            }
        }
        repositories {
            val out = findProperty("mavenOut") as String?
            if (out != null) maven { name = "dist"; url = uri(out) }
        }
    }
}
