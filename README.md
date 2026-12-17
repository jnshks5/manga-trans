# 만화 역식 (MangaTrans)

Android 화면에 띄운 만화(일본어, 영어)를 자동으로 한국어로 번역해, 원래 말풍선 위에 덮어 보여주는 앱입니다.

- 접근성 서비스로 화면을 캡처하고, 화면이 멈추면 자동으로 번역합니다.
- 번역 엔진: Claude API(고품질) 또는 Google ML Kit(기기 내, 무료)
- Android 11 이상, arm64 기기

## 설치
[Releases](../../releases)에서 최신 APK를 받아 설치합니다. 이후 업데이트는 앱 안의 "업데이트 확인" 버튼으로 할 수 있습니다.

Android 13 이상에서 접근성 설정의 항목이 회색으로 막혀 있으면 **설정 > 앱 > 만화 역식 > ⋮ > 제한된 설정 허용**을 먼저 눌러 주세요.

## 새 버전 배포
```bash
git tag v0.2.0
git push origin v0.2.0
```
GitHub Actions가 서명된 APK를 빌드해 Releases에 올립니다. 버전 번호는 태그에서 정해지며, 이전 버전보다 커야 합니다.

필요한 저장소 Secrets: `SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_PASSWORD`

## 로컬 빌드
```bash
JAVA_HOME=~/android-dev/jdk17 ./gradlew assembleRelease
```
서명 키는 `~/android-dev/keys/keystore.properties`에서 읽습니다(저장소에 포함하지 않음).
