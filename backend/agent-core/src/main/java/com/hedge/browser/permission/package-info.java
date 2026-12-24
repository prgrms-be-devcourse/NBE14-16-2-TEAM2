/**
 * B 담당: 폰의 브라우저로 열 사이트의 허용과 해제. site_permissions 테이블.
 *
 * <p>잠금 순서는 devices → tasks(ID가 작은 것부터) → site_permissions → planned_actions → browser_commands → users.
 * 같은 행을 함께 잠그는 코드는 이 순서를 지켜야 교착이 없음.
 *
 * <p>서버가 직접 접속할 때의 내부 주소 차단(DNS, 리다이렉트)은 com.hedge.web의 PageReader가 담당.
 */
package com.hedge.browser.permission;
