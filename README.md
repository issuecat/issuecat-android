# Issuecat for Android

앱 안에서 고객이 문의·문제 신고를 보내고 운영자의 답을 받는 Issuecat 문의 창입니다. 창은 Issuecat이 웹으로 제공하므로, 앱은 한 줄로 열기만 합니다. minSdk 24, Kotlin, 다른 라이브러리는 필요 없습니다.

## 설치

Maven Central에 있습니다. 앱 모듈의 `build.gradle.kts`에 한 줄을 더합니다(새 프로젝트는 `mavenCentral()`이 이미 저장소에 있습니다).

```kotlin
dependencies {
    implementation("com.issuecat:issuecat-android:1.3.1")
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

흔들면 바로 신고 창이 아니라 화면 아래에 작은 시트가 먼저 뜹니다(스레드 앱 방식): 「앱에 문제가 있나요?」·「문제 신고하기」 단추·「흔들어서 문제 신고」 스위치. 단추를 눌러야 신고 창이 흔든 순간의 화면 그림을 싣고 열립니다(1초에 한 번). 그 아래 「궁금한 점이나 요청은 문의하기로 ›」는 문의 갈래로 엽니다.

스위치는 앱을 쓰는 사람이 이 기기에서만 끄는 것이고, 기기에 저장돼 앱을 다시 켜도 그대로입니다. 끌 때 시트에 「이제 흔들어도 이 창이 뜨지 않아요. 문제는 앱의 문의하기에서도 신고할 수 있어요.」 한 줄이 보입니다 — 앱 안의 다른 길을 적으려면 configure에 `shakeOffHint`를 줍니다. 앱 설정 화면에 같은 스위치를 두려면 `Issuecat.shakeToReport`(기본 true)를 읽고 씁니다.

```kotlin
Issuecat.configure(this, installKey = "INSTALL_KEY", shakeOffHint = "설정 › 고객센터에서 문제를 신고할 수 있어요")
Issuecat.shakeToReport = false   // 앱 설정 화면의 스위치에서(configure 뒤)
```

가속도 센서로 받고(권한 없음), 화면이 앞에 있을 때만 센서를 켭니다. 한 번 튄 값이 아니라 0.25초 넘게 계속 흔들어야 뜹니다(Square Seismic·Sentry와 같은 기준 — 내려놓기·부딪힘·걷기는 안 뜸). 에뮬레이터는 Extended controls › Virtual sensors에서 흔듭니다. 앱 전체에서 끄려면 `Issuecat.configure(this, installKey = "INSTALL_KEY", shake = false)`입니다.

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
