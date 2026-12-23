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
- **타입 검사에서 `global.css`를 찾지 못할 때:** `npx expo start`를 한 번 실행하면 필요한 파일(`expo-env.d.ts`)이 만들어집니다.

## 폴더

| 폴더 | 내용 |
| --- | --- |
| `src/app` | 화면. 파일 이름이 주소가 됩니다. 화면이 아닌 코드는 두지 않습니다. |
| `src/app/(tabs)` | 로그인한 뒤의 화면. 채팅, 사이트, 설정 |
| `src/api` | 서버 요청 |
| `src/components` | 여러 화면에서 쓰는 부품 |
| `src/constants`, `src/hooks` | 색과 간격, 밝은·어두운 화면 처리 |

## 함께 지킬 것

- **서버 요청:** 화면에서 `fetch`를 직접 쓰지 않고 `src/api/client.ts`의 `apiRequest`를 씁니다. 실패는 모두 `ApiError`로 오며, `message`가 아니라 `code`로 구분합니다.
- **패키지 추가:** `npm install` 대신 `npx expo install <패키지>`를 씁니다. SDK 58에 맞는 버전이 설치됩니다.
- **취약점 경고:** `npm audit fix --force`는 쓰지 않습니다. Expo와 맞지 않는 버전으로 바뀔 수 있습니다.
- **환경 변수:** `EXPO_PUBLIC_` 값은 앱에 그대로 들어가므로 비밀번호나 키를 넣지 않습니다.

## PR 올리기 전에

CI는 백엔드만 빌드합니다. 앱은 직접 확인합니다. (`app` 폴더에서)

```bash
npm run lint
```

```bash
npx tsc --noEmit
```
