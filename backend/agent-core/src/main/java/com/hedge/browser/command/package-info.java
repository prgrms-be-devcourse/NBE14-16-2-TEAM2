/**
 * B 담당: 폰에 보낼 명령의 저장, 전달, 결과 수신. browser_commands 테이블.
 *
 * <p>잠금 순서는 devices → tasks → site_permissions → browser_commands. 같은 행을 함께 잠그는 코드는 이 순서를 지켜야 교착이 없음.
 *
 * <p>작업 상태, 승인, 사이트 권한은 {@link com.hedge.browser.command.TaskFollowUp},
 * {@link com.hedge.browser.command.ApprovedPlanReader}, {@link com.hedge.browser.command.SitePermissionCheck}의
 * 구현으로 확인함. 구현이 없으면 명령을 전달하지 않음.
 */
package com.hedge.browser.command;
