// taskId: 페이지를 연 작업. 브라우저는 하나라 다른 작업이 열면 앞 작업의 페이지가 사라짐
export type OpenPage = { id: number; url: string; taskId: number };

export type Pages = {
  current: OpenPage | null;
  leftUrls: Readonly<Record<number, string>>; // 다른 작업이 페이지를 바꾸기 전에 있던 주소. 키는 taskId
};

export const NO_PAGES: Pages = { current: null, leftUrls: {} };

// 페이지를 열 때마다 새 번호를 줌. 번호가 같으면 같은 주소를 다시 열 때 WebView가 새로 만들어지지 않아 요청을 보내지 않음
// currentUrl: 지금 페이지의 주소. 연 뒤에 이동했을 수 있으므로 처음 연 주소와 다를 수 있음
export function openNext({ current, leftUrls }: Pages, taskId: number, url: string, currentUrl: string): Pages {
  return {
    current: { id: (current?.id ?? 0) + 1, url, taskId },
    leftUrls: current ? { ...leftUrls, [current.taskId]: currentUrl } : leftUrls,
  };
}

// 이 작업이 연 페이지가 열려 있는지. 다른 작업의 페이지는 보여 주지도 읽지도 않음
export function isPageOf({ current }: Pages, taskId: number): boolean {
  return current?.taskId === taskId;
}

// 다른 작업이 페이지를 바꿨을 때 다시 열 주소. 이 작업의 페이지가 열려 있거나 연 적이 없으면 null
export function findLeftUrl(pages: Pages, taskId: number): string | null {
  return isPageOf(pages, taskId) ? null : (pages.leftUrls[taskId] ?? null);
}

// 직접 하기 카드의 페이지가 닫혀 있을 때 열 주소. 열려 있으면 null
// 앱을 껐다 켜면 보던 주소를 모르므로 카드에 적힌 사이트의 첫 화면을 엶
export function findHandoffUrl(pages: Pages, taskId: number, siteOrigin: string): string | null {
  return isPageOf(pages, taskId) ? null : (findLeftUrl(pages, taskId) ?? siteOrigin);
}
