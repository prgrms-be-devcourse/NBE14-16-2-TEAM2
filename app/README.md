# 햇지 앱

Expo SDK 58, React Native로 만드는 Android 앱입니다. 지금은 뼈대만 있고 로그인, 채팅, 승인 같은 기능은 아직 없습니다.

## 처음 실행하기

Node.js 22.12 이상과 Android 폰이 필요합니다. 폰에는 Play 스토어에서 **Expo Go**를 설치합니다.

**1. 패키지 설치하기** (`app` 폴더에서)

```bash
npm ci
```

**2. 서버 주소 설정하기** (`app` 폴더에서)

```bash
cp .env.example .env
```

`.env`의 `EXPO_PUBLIC_API_URL`에 서버 주소를 채웁니다. 포트는 레포 루트 `.env`의 `API_PORT`와 같아야 합니다.

| 실행하는 곳 | 주소 |
| --- | --- |
| 실제 폰 | `http://{PC의 와이파이 IP}:8080` |
| Android 에뮬레이터 | `http://10.0.2.2:8080` |

PC의 와이파이 IP는 macOS에서 `ipconfig getifaddr en0`, Windows에서 `ipconfig`로 확인합니다. 실제 폰에서 `localhost`는 PC가 아니라 폰 자신을 가리킵니다.

앱 안의 브라우저를 시험하려면 [연습용 신청서](../practice/README.md)를 켜고, 레포 루트 `.env`의 `PRACTICE_SITE_ORIGINS`에 그 주소를 경로 없이 넣습니다(예: `http://{PC의 와이파이 IP}:8090`). 앱의 `.env`에는 넣지 않습니다. 서버가 시작할 때 이 주소를 미리 허용해 둡니다. 전에 허용을 해제했다면 사이트 허용 카드가 먼저 나오니, 카드에서 다시 허용합니다. 채팅에서 신청서의 주소와 함께 요청하면 앱이 서버의 명령을 받아 신청서를 읽고, 승인한 뒤 제출합니다. 앱은 채팅 탭이 보이는 동안에만 명령을 받습니다. `api`와 `worker`가 모두 켜져 있어야 합니다.

**3. 앱 실행하기** (`app` 폴더에서)

```bash
npx expo start
```

폰과 PC를 같은 와이파이에 연결하고, 터미널의 QR 코드를 Expo Go로 찍습니다.

**4. 서버 연결 확인하기**

[backend/README.md](../backend/README.md)를 보고 API를 켠 뒤, 앱의 설정 탭에서 **서버 연결 확인**을 누릅니다. `서버에 연결됐어요.`가 나오면 됩니다.

### 자주 막히는 곳

- **QR 코드를 찍어도 열리지 않을 때:** 기기 사이의 통신을 막는 와이파이일 수 있습니다. PC를 폰의 핫스팟에 연결합니다.
- **`APP_NETWORK_ERROR`가 나올 때:** API가 켜져 있는지, `.env`의 IP와 포트가 맞는지 확인합니다. 와이파이를 옮기면 IP가 바뀔 수 있습니다.
- **`.env`나 코드를 바꿨는데 그대로일 때:** 터미널에서 `r`을 눌러 새로고침합니다. 그래도 그대로면 `npx expo start --clear`로 다시 켭니다.
- **로컬 DB를 초기화한 뒤 입력이나 제출이 `RESULT_UNKNOWN`으로 끝날 때:** 명령 번호가 1부터 다시 시작해 폰에 남은 실행 기록과 겹친 것입니다. DB를 초기화하면 폰의 설정에서 Expo Go의 앱 데이터도 지우고 다시 로그인합니다.
- **타입 검사에서 `global.css`를 찾지 못할 때:** `npx expo start`를 한 번 실행하면 필요한 파일(`expo-env.d.ts`)이 만들어집니다.

## 폴더

| 폴더 | 내용 |
| --- | --- |
| `src/app` | 화면. 파일 이름이 주소가 됩니다. 화면이 아닌 코드는 두지 않습니다. |
| `src/app/(tabs)` | 로그인한 뒤의 화면. 채팅, 사이트, 설정 |
| `src/api` | 서버 요청 |
| `src/browser` | 서버의 명령을 받아 앱 안의 브라우저를 조작하고 결과를 보내는 코드 |
| `src/device` | 이 폰의 등록과 기기 번호 |
| `src/components` | 여러 화면에서 쓰는 부품 |
| `src/constants`, `src/hooks` | 색과 간격, 밝은·어두운 화면 처리 |

## 화면을 읽고 조작하는 스크립트

> 명령과 결과의 형식은 [공통 계약](../docs/contracts/02-browser.md)을 따릅니다. 지금 스크립트는 계약 1.2.0에 맞춰져 있습니다.

`src/browser/page-script.ts`의 `buildPageScript(command)`가 WebView에 넣을 코드를 만듭니다. 페이지 안에서는 계약의 `executeCommand(command)`가 실행됩니다.

```tsx
webViewRef.current?.injectJavaScript(buildPageScript(command));

// onMessage
const { commandId, result } = JSON.parse(event.nativeEvent.data) as PageMessage;
```

| 명령 | 앱이 할 일 |
| --- | --- |
| `OPEN` | 앱이 주소를 열고, 다 열리면 같은 `commandId`로 `READ`를 실행합니다. 스크립트에는 `OPEN`을 보내지 않습니다. |
| `READ`, `INPUT`, `SCROLL` | `result`를 그대로 서버에 보냅니다. |
| `CLICK` | 성공하면 `screen`이 `null`로 옵니다. 새 페이지가 뜨거나 화면이 멈춘 뒤, 같은 `commandId`로 `READ`를 실행해 받은 `result`를 서버에 보냅니다. |

- **실패해도 화면이 함께 올 수 있습니다.** 참고용이라 그 화면의 번호로는 명령을 보내지 않습니다. 다음 명령을 보내려면 `READ`부터 실행합니다.
- **허용한 사이트에서만 실행합니다.** 앱은 명령을 실행하기 직전마다 `GET /api/sites`로 허용한 사이트를 조회하고, `siteOrigin`이 목록에 없으면 `SITE_NOT_ALLOWED`로 답합니다. 조회하지 못하면 실행하지 않고 결과도 보내지 않으며, 기한 안에 같은 명령을 다시 받아 시도합니다. WebView에 넣은 코드도 지금 페이지가 `siteOrigin`과 다르면 명령을 페이지에 넘기지 않고 `screen` 없이 `SITE_NOT_ALLOWED`로 답합니다. `CLICK` 뒤에 이어서 실행하는 `READ`도 같으므로, 원래 명령의 `siteOrigin`을 그대로 넣습니다.
- **비밀번호, 인증번호, 카드 정보 칸은 읽거나 입력하지 않습니다.** 인증번호와 카드 정보는 `autocomplete`가 `one-time-code`이거나 `cc-`로 시작하는 칸만 알아봅니다. `hasPasswordField`는 비밀번호 칸이 있을 때만 `true`입니다.
- **누르거나 입력하기 전에 스크립트가 화면을 비교합니다.** 마지막으로 읽은 뒤 주소, 항목(번호·종류·이름), 제출 대상 중 하나라도 바뀌었으면 실행하지 않고 `SCREEN_CHANGED`로 답합니다. 페이지가 새로 열렸을 때도 같습니다. 화면은 그대로인데 번호가 없거나 종류가 맞지 않으면 `ELEMENT_NOT_FOUND`입니다. 앱은 화면을 따로 비교하지 않고 받은 코드를 그대로 서버에 보냅니다.
- **제출 버튼에는 `expectedTarget`이 꼭 필요합니다.** 없거나 지금 제출 대상과 다르면 누르지 않고 `SCREEN_CHANGED`로 답합니다.
- **읽기로 표시된 `CLICK`은 링크만 누릅니다.** `isWrite`가 `false`인데 누를 항목이 버튼이면 종류가 맞지 않는 것으로 보고 `ELEMENT_NOT_FOUND`로 답합니다.
- **예상하지 못한 오류가 나면 `isWrite`로 나눠 답합니다.** 읽기는 `PAGE_LOAD_FAILED`, 쓰기는 `RESULT_UNKNOWN`입니다. 입력과 제출은 `isWrite`가 `false`로 잘못 와도 쓰기로 봅니다.
- **제출하기 전에 스크립트가 값을 비교합니다.** `expectedValues`의 칸 번호, 항목 이름, 값이 화면과 하나라도 다르거나, 승인하지 않은 칸에 값이 있으면 누르지 않고 `VALUE_MISMATCH`로 답합니다. 제출 버튼에 `expectedValues`가 없으면 승인한 칸이 없는 것으로 보고, 폼에 값이 하나라도 있으면 막습니다. 사이트가 스스로 넣는 숨은 값(`type=hidden`)은 비교하지 않습니다.
- **입력하기 전에 칸 이름을 비교합니다.** `INPUT`의 `label`이 지금 칸의 이름과 다르면 입력하지 않고 `SCREEN_CHANGED`로 답합니다.
- **`items`와 `submissionTargets`는 고치지 않고 서버에 보냅니다.** 폼의 이름도, 폼 앞의 제목도 없는 제출 버튼은 `submissionTargets`에 없습니다.
- **스크립트는 매번 함께 들어갑니다.** 페이지가 바뀌었는지 앱이 확인하지 않아도 됩니다.
- **결과가 오지 않을 수 있습니다.** 입력만 해도 다른 페이지로 넘어가는 사이트가 있습니다. 결과가 오기 전에 새 페이지가 뜨면 `CLICK`처럼 `READ`를 이어서 실행합니다.
- **새 창으로 열리는 링크:** WebView에 `setSupportMultipleWindows={false}`를 넣어야 같은 화면에서 열립니다.
- **메시지는 페이지도 보낼 수 있습니다.** 기다리는 `commandId`와 다른 메시지는 버립니다.
- **읽지 못하는 것:** `iframe`과 shadow DOM의 내용, 파일 칸, 글을 꾸미는 편집기(`contenteditable`)

스크립트를 고칠 때는 `src/browser/page-runtime.js`를 고치고 아래 명령으로 앱에 넣을 파일을 다시 만듭니다. PC 브라우저의 개발자 도구에 이 파일을 붙여 넣고 `await __hedge.executeCommand({ commandId: 1, type: 'READ', isWrite: false, siteOrigin: location.origin })`를 실행하면 앱 없이 시험할 수 있습니다.

```bash
npm run build:page-script
```

## 멈춤과 이어서 하기

> 서버의 취소(`/cancel`)와 이어서 하기(`/resume`) API는 HEDGEV2-40에서 만듭니다. 그 전에는 누르면 실패 안내가 나옵니다.

- **[멈춤]은 폰에서 먼저 막습니다.** 누르는 즉시 그 작업의 새 명령을 가져오거나 실행하지 않고, 서버에 취소를 요청합니다. 이미 누르기 시작한 명령은 되돌릴 수 없어 끝까지 실행하고 결과를 보냅니다.
- **취소에 실패해도 계속 막습니다.** [다시 멈추기]나 [이어서 하기]를 누를 때까지 앱이 그 작업을 진행하지 않습니다. 멈춘 작업의 번호를 폰에 저장하므로 앱을 껐다 켜도 막습니다.
- **취소한 뒤에도 `READ`가 올 수 있습니다.** 이미 보낸 쓰기가 반영됐는지 확인하는 것이며, [멈춤]을 누른 작업에서는 다른 명령을 실행하지 않습니다. 확인하는 동안 안내 줄에 "사이트에 반영됐는지 확인하는 중이에요."가 나옵니다.
- **이어서 하기는 앱을 열 때 작업마다 한 번만 저절로 요청합니다.** 채팅 탭이 열려 있는 동안 또 `AWAITING_APP`이 되면 [이어서 하기]를 눌러야 합니다.
- **직접 로그인은 직접 하기 카드가 왔을 때만 할 수 있습니다.** 이때만 앱 안의 브라우저를 만질 수 있습니다. 앱을 껐다 켜서 페이지가 닫혔으면 [열기]로 카드의 사이트를 엽니다.

## 함께 지킬 것

- **서버 요청:** 화면에서 `fetch`를 직접 쓰지 않고 `src/api/client.ts`의 `apiRequest`를 씁니다. 실패는 모두 `ApiError`로 오며, `message`가 아니라 `code`로 구분합니다.
- **패키지 추가:** `npm install` 대신 `npx expo install <패키지>`를 씁니다. SDK 58에 맞는 버전이 설치됩니다.
- **취약점 경고:** `npm audit fix --force`는 쓰지 않습니다. Expo와 맞지 않는 버전으로 바뀔 수 있습니다.
- **환경 변수:** `EXPO_PUBLIC_` 값은 앱에 그대로 들어가므로 비밀번호나 키를 넣지 않습니다.

## PR 올리기 전에

CI는 백엔드만 빌드합니다. 앱은 직접 확인합니다. (`app` 폴더에서)

```bash
npm test
```

```bash
npm run lint
```

```bash
npx tsc --noEmit
```
