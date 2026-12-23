# Worker 부록 | Visual Lab

이 폴더는 Android 빌드와 독립적입니다. 기본 가상 시연 및 기기 사진 편집에는 Worker 실행이 필요 없습니다. 제출본에는 운영용 호스트, 계정 식별자, 인증서 지문, 키 및 실제 인증값을 넣지 않았습니다.

- `2026-12-19-worker.mjs`는 HTTPS 요청을 받아 OAuth 상태와 복귀 티켓을 검증하고, 승인된 비즈니스와 Instagram 계정 확인 후 세션 단위로 게시물과 성과를 처리합니다. SQLite 기반 Durable Object의 바인딩은 STUDIO, 클래스는 Studio입니다.
- `2026-12-19-policy-pages.mjs`는 개인정보처리방침과 삭제 안내를 렌더링합니다.
- `2026-12-23-worker.example.toml`은 구조 설명용 비활성 설정입니다. 실제 운영 설정은 제출하지 않습니다.

## 로컬 확인

Node.js가 설치돼 있으면 이 폴더에서 다음 두 명령으로 구문을 확인할 수 있습니다.

```sh
node --check 2026-12-19-worker.mjs
node --check 2026-12-19-policy-pages.mjs
```

Cloudflare Workers 런타임을 사용하는 모듈입니다. 로컬에 Wrangler가 이미 있는 경우에만 예시 설정으로 `wrangler dev --local --config 2026-12-23-worker.example.toml`을 실행할 수 있습니다. 호스트 검증과 승인 조건이 적용되므로 예시 설정에서는 인증 요청이 거절됩니다. 이 과정에 실제 토큰이나 키를 넣지 않습니다. 채점용 앱을 실행할 때는 생략합니다.

## 기존 승인 환경에 필요한 설정의 역할

1. ORIGIN은 승인된 HTTPS 원점입니다. Meta에 등록하는 경로는 `/oauth/meta/callback`, 앱 복귀는 `/app/complete`입니다. Android Gradle 속성 visualLabHost에는 원점의 호스트 부분만 대응합니다. CERT_SHA256은 앱 서명 지문으로 App Links 검증에 사용합니다.
2. APP_ID 및 CONFIG_ID는 승인 앱의 Unified Login 구성, BUSINESS_ID와 IG_ID는 접근 가능한 단일 비즈니스와 계정을 검증하기 위한 제한값입니다. 기존 읽기 범위는 instagram_basic과 instagram_manage_insights입니다.
3. APP_SECRET과 KEY_HEX는 서버 측 비밀 저장소에서만 관리합니다. Android, 설정 파일, 로그, Git에 기록하지 않습니다. 기존 인증과 자산 검증, 공개 정책과 데이터 처리 조건이 충족된 환경만 실계정 경로를 사용합니다.
4. 앱 세션은 15분입니다. 장기 자격 저장과 API 이미지 중계 및 해당 이미지의 얼굴 처리는 비활성 상태로 유지합니다. 소스에 포함된 조건부 코드가 운영 활성화를 의미하지 않습니다.

이 부록을 배포하거나 운영 서비스의 권한 또는 과금 설정을 바꿀 필요가 없습니다.
