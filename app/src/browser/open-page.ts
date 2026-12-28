export type OpenPage = { id: number; url: string };

// 페이지를 열 때마다 새 번호를 줌. 번호가 같으면 같은 주소를 다시 열 때 WebView가 새로 만들어지지 않아 요청을 보내지 않음
export function openNext(previous: OpenPage | null, url: string): OpenPage {
  return { id: (previous?.id ?? 0) + 1, url };
}
