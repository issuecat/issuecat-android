# Issuecat for Android

앱 안에서 고객이 문의·문제 신고를 보내고 운영자의 답을 받는 Issuecat 문의 창입니다. 창은 Issuecat이 웹으로 제공하므로, 앱은 한 줄로 열기만 합니다. minSdk 24, Kotlin, 다른 라이브러리는 필요 없습니다.

## 설치

Maven Central에 있습니다. 앱 모듈의 `build.gradle.kts`에 한 줄을 더합니다(새 프로젝트는 `mavenCentral()`이 이미 저장소에 있습니다).

```kotlin
dependencies {
    implementation("com.issuecat:issuecat-android:1.2.0")
}
```

Maven Central을 못 쓸 때(사내망 등)는 Issuecat이 같은 판을 직접 내주는 주소를 `settings.gradle.kts`의 저장소에 더합니다.

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://issuecat.com/maven")
    }
}
```

## 사용

```kotlin
import com.issuecat.Issuecat

// Application.onCreate에서 한 번
Issuecat.configure(this, installKey = "INSTALL_KEY")

// 「문의하기」 단추에서 — 지금 화면의 Activity를 넘깁니다
Issuecat.open(this)
```

설치키는 Issuecat 운영 화면의 설정에서 확인합니다. 인터넷 권한(`INTERNET`)은 이 라이브러리가 매니페스트에 넣어 줍니다. 자세한 설치 순서(로그인한 사람 잇기·답 푸시·시험 문의 확인)는 https://issuecat.com/install/mobile/android 에 있습니다.

## 흔들어 신고 (기본으로 켜짐)

configure를 부르면 휴대폰을 흔들 때 앞에 있는 화면 위에 신고 창이 지금 화면 그림을 싣고 열립니다(`Issuecat.open(activity, kind = "report")`와 같음, 1초에 한 번). 가속도 센서로 받고(권한 없음), 화면이 앞에 있을 때만 센서를 켭니다. 에뮬레이터는 Extended controls › Virtual sensors에서 흔듭니다. 끄려면 `Issuecat.configure(this, installKey = "INSTALL_KEY", shake = false)`입니다.

## 들어 있는 것

| 객체 | 하는 일 |
| --- | --- |
| `Issuecat` | 문의 창 열기 (`Issuecat.open(activity)`) |
| `IssuecatUsage` | 앱 이용 기록 보내기 |
| `IssuecatReplay` | (선택) 앱 화면 녹화 |
| `IssuecatReport` | 앱이 문제 신고 창을 직접 그릴 때 신고 보내기 |
| `IssuecatInbox` | 앱이 직접 그릴 때 운영자 답 읽기·답장 |
| `IssuecatPush` | 답 푸시용 기기 토큰 등록 |

보통은 `Issuecat`만 씁니다. 나머지는 필요할 때 가져다 씁니다.

## 새 판 받기

`implementation` 줄의 판 번호를 올립니다.

## 라이선스

MIT. © JOJI COMPANY
