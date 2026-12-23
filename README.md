# Visual Lab | 실행 안내

2026.12.23 · 스마트앱프로그래밍 기말 프로젝트

Visual Lab은 과거 Instagram 게시물의 성과와 사진 특징을 살펴보고 다음 게시물의 표지와 캐러셀 순서를 결정하는 Android 앱입니다. **기본 시연에는 Instagram 계정, API 키, Worker 배포가 필요 없습니다.**

## Android Studio에서 실행하기

1. ZIP 전체를 압축 해제합니다. **Android Studio → Open → `VisualLab`** 을 엽니다. `settings.gradle`과 `gradlew`가 보이는 폴더입니다. 상위 폴더와 `app` 하위 폴더는 선택하지 않습니다. 기기 테스트가 형제 폴더 `visual_lab_test_images`를 참조하므로 위치를 유지합니다.
2. Android SDK Platform 37을 설치하고 Gradle JDK는 Android Studio 내장 JDK, Gradle은 프로젝트 Wrapper로 설정합니다. 최초 동기화 시 필요한 공개 의존성이 캐시에 없으면 인터넷 연결이 필요합니다.
3. Gradle Sync가 끝나면 **Build Variants → app → debug**를 선택합니다. Android 15(API 35) 에뮬레이터 또는 Android 8.0(API 26) 이상 기기를 선택하고 Run ▶ app을 누릅니다.
4. 첫 화면 오른쪽의 **가상 데이터** 표시를 확인합니다. 기본 설정은 인증 호스트가 비어 있어 Instagram 연결 버튼이 비활성화됩니다. 연결 설정을 입력할 필요가 없습니다.

빌드 기준은 Gradle 9.3.1, Android Gradle Plugin 9.1.1, Kotlin 2.2.10, KSP 2.3.4, Java 소스 수준 17, compileSdk 37, targetSdk 35, minSdk 26입니다. 이 프로젝트를 검증한 Gradle JVM은 Android Studio 내장 JBR 25입니다.

터미널을 이용한다면 `VisualLab` 폴더에서 다음 명령을 실행합니다. Android SDK 경로를 Android Studio에서 먼저 설정하거나 ANDROID_HOME을 지정합니다.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

Windows에서는 `gradlew.bat :app:assembleDebug :app:testDebugUnitTest`를 실행합니다. macOS나 Linux에서 실행 권한이 유실되면 `sh gradlew :app:assembleDebug`를 사용할 수 있습니다. 결과물은 `app/build/outputs/apk/debug/app-debug.apk`입니다.

## 계정 없이 확인할 수 있는 기능

| 순서 | 조작 | 확인할 결과 |
|---|---|---|
| 1. Discover | 도달 → 저장 → 공유를 차례로 누릅니다. | 가상 성과에 따라 대표 사진과 정렬이 바뀝니다. 초기 예시는 고정된 시연 자료입니다. |
| 2. 사진 준비 | 기기에 사진이 없다면 동봉한 `visual_lab_test_images`의 `01_original.png`, `04_same_subject.png`, `05_same_color.png`를 구동 중인 에뮬레이터에 드래그해 복사합니다. | Files의 Downloads에서 확인합니다. 사진 선택기에 보이지 않으면 Files에서 Pictures로 복사한 뒤 사진 선택기를 다시 엽니다. 개인 사진이 없어도 됩니다. |
| 3. Select | **사진 선택**에서 3장을 고르고 분석이 끝나면 하단 후보들을 번갈아 누릅니다. | 두 이미지의 팔레트·휘도 분포·밝기·채도 차이가 표시됩니다. **분석 근거**를 펼치면 세부 비교가 나옵니다. 얼굴 상자는 기기에서 검출한 사각형입니다. |
| 4. 썸네일 실험 | 중앙 후보를 누르고 1대1과 4대5를 전환합니다. 이동 여백이 있을 때 크롭 위치를 조절하고 **Select 복귀**를 누릅니다. | 고정된 모의 격자와 크롭 전후를 비교합니다. 실제 탐색 노출이나 클릭률은 예측하지 않습니다. |
| 5. Compose | Select에서 첫 후보를 **표지로 지정**한 뒤 다른 사진을 눌러 **구성에 포함**합니다. 두 장 이상과 표지가 정해지면 하단 **구성 확정 → Compose**를 누릅니다. | 사진 선택 후 앞으로·뒤로 또는 길게 눌러 이동합니다. 인접 변화, 재배열 전후, 전체 쌍 분석과 중복 후보를 확인합니다. |
| 6. 저장·복원 | **최종안 저장** → 작업명과 목표 입력 → 저장 → **보관함** → **작업 열기**를 누릅니다. | 사진 순서와 표지가 복원됩니다. 원본 삭제나 접근 권한 상실 시 해당 사진을 다시 연결해야 합니다. |

기기 사진을 고르기 전의 예시 화면과 로컬 사진 편집은 구분됩니다. 분석·저장을 시험하려면 사진 선택기에서 직접 사진을 선택하십시오. 동봉한 12개 PNG는 AI 합성 원본 7장, 변환본 2장, 재사용본 3장입니다. 실제 Instagram 게시물이나 성과가 아닙니다. 예시 화면은 debug 전용입니다.

## 선택 시연 · 가상 게시물로 Discover의 비교 모드 열기

기본 시연에는 이 단계가 필요 없습니다. 세 분석 모드와 목표 비교까지 보려면 Python 3가 있는 컴퓨터에서 다음 예제를 사용할 수 있습니다. 외부 통신 없이 동봉된 합성 테스트 구성에서 시각을 새로 넣고 출처를 DEMO로 표시합니다. 기기의 자동 날짜와 시간을 확인합니다. **테스트용 JSON 원본은 앱에 바로 가져오지 마십시오.** 원본은 자동 시험용 통신 형식이며 유효 시간이 고정돼 있습니다.

압축을 푼 `VisualLab` 폴더에서 아래 코드를 Python 3로 실행합니다. 예를 들어 이 폴더에 `2026-12-23-demo.py`로 저장하고 `python3 2026-12-23-demo.py`를 실행합니다. 생성한 JSON만 기기의 Downloads에 복사하고 Discover의 **스냅샷 가져오기**에서 선택합니다.

```python
from datetime import datetime, timedelta, timezone
from pathlib import Path
import json

src = Path("app/src/androidTest/assets/2026-12-19-synthetic-worker.json")
data = json.loads(src.read_text(encoding="utf-8"))
now = datetime.now(timezone.utc).replace(microsecond=0) - timedelta(seconds=10)

def iso(t):
    return t.isoformat().replace("+00:00", "Z")

data.update(source="DEMO", transport="SNAPSHOT", apiVersion=None,
            collectedAt=iso(now), expiresAt=iso(now + timedelta(minutes=29)))
scores = {"reach": [5000, 3400, 1800], "saved": [80, 150, 42],
          "shares": [18, 26, 80]}
for i, parent in enumerate(data["parents"]):
    parent["postedAt"] = iso(now - timedelta(days=[3, 12, 50][i]))
    for item in data["observations"]:
        if item["parentKey"] == parent["parentKey"]:
            item.update(observedAt=iso(now - timedelta(seconds=1)), collectedAt=iso(now),
                        state="VALUE", reason=None,
                        value=scores.get(item["metric"], [25, 35, 12])[i])
out = Path(now.strftime("%Y-%m-%d-VisualLab-Demo-%H%M%S.json"))
with out.open("x", encoding="utf-8") as file:
    json.dump(data, file)
print(out.name)
```

- 가상 게시물 3건과 지표값 33개가 표시됩니다. 과거 성과에서 **목표 비교 ＋ → 저장 목표와 비교**를 선택하면 도달과 저장에서 서로 다른 대표 사례를 확인할 수 있습니다. 유사 조건에서 기간을 바꾸고, 엄격 비교에서 표본이 부족해 판단을 보류하는 상태를 확인합니다.
- 가상 스냅샷은 생성 후 약 29분만 사용합니다. 만료되면 새로 생성합니다. 이 시간은 실제 OAuth 세션의 수명과 별개입니다. 가상 사례에는 실제 계정 사진이나 인사이트 캡처를 연결하지 마십시오.

## 실계정 기능과 검증 범위

- Instagram 연결은 기존 승인 계정, 공식 브라우저, 별도 서버와 서명 검증이 필요합니다. 서버 구성은 상위 폴더의 `Worker` 부록에 정리했습니다. 평가용으로 개인 계정 로그인이나 서버 배포를 요청하지 않습니다.
- 실계정의 사진은 사용자가 보유한 원본을 연결했습니다. API 이미지 자동 중계, 해당 이미지의 얼굴 분석, 장기 연결은 운영 보류 상태입니다. 사용자가 직접 고른 기기 사진에 대한 기존 얼굴 상자 분석은 유지됩니다.
- OCR 검토는 실제 API 캐러셀과 순서를 확인한 소유 원본, 사용자가 선택한 캡처가 필요합니다. 가상 자료에서는 이 경로를 열 수 없습니다. 슬라이드별 비중은 같은 관측에서 확인한 좋아요 합계 기준입니다. 개별 노출량이나 전환율을 뜻하지 않습니다.
- 이전 버전은 실계정 24건과 유효 지표값 264개를 확인했습니다. 최종 UI에서는 실계정 8건과 유효 지표값 88개를 확인했습니다. 게시물당 지표 종류는 11종입니다.
- 최종 UI에서 최신 캡처의 6장 승인과 중복 처리, 합계 251회와 비중, 내부 3번 참고 사진의 Select 인계, 후보 두 장의 Compose 편집·저장·복원에 성공했습니다.
- 최종 UI의 추가 페이지 요청은 두 차례 모두 `SESSION_UNAVAILABLE`이 반환돼 16건·24건과 페이지 추가 후 선택 상태 유지 검증이 미완료입니다. 서버 내부 원인은 확정되지 않았습니다.

앱의 실행 코드와 UI는 `app/src/main`, 가상 미리보기는 `app/src/debug`, 단위 시험과 기기 시험은 각각 `app/src/test`와 `app/src/androidTest`에 있습니다. 개인 사진, 실계정 캡처 및 인증 자격은 포함하지 않았습니다.
