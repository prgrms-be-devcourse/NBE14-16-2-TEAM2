package com.hedge.browser.permission;

/**
 * 해제하는 사이트에 남은 작업, 제안, 명령을 정리할 자리. 작업(17), 명령(18), 제안(19)의 서비스가 준비되면 구현 하나로 연결함.
 *
 * <p>모두 해제하는 트랜잭션(READ_COMMITTED) 안에서 아래 순서로 호출됨. 새 트랜잭션을 열면 안 됨.
 * 잠금 순서는 tasks(ID가 작은 것부터) → site_permissions → planned_actions → browser_commands → users.
 */
public interface SiteWorkCanceller {

    // 이 사용자의 끝나지 않은 작업과 결과 확인이 필요한 작업을 모두 ID가 작은 것부터 FOR UPDATE. 권한 행을 잠그기 전에 호출됨
    // 조건으로 한 번에 잠그면 인덱스 순서로 잠기므로 ID를 먼저 읽고 하나씩 잠금
    // 제안이나 명령이 아직 없는 작업도 권한 행을 잠그기 직전에 추가할 수 있어 사이트로 좁히지 않음
    void lockTasks(long userId, long siteId, String siteOrigin);

    // 실행 중이거나 반영 여부를 확인하는 작업이 있는지. 보낸 쓰기 명령의 결과를 모르면 true
    // 권한 행을 잠근 뒤에 호출되므로 이 사이트의 명령이 새로 전달되지는 않음. 잠금을 기다리는 동안 바뀐 상태를 읽어야 함
    boolean isExecuting(long userId, long siteId, String siteOrigin);

    // 아직 실행하지 않은 제안과 명령을 사이트로 다시 찾아 제안, 명령 순서로 취소. 반영됐을 수 있는 쓰기를 성공, 실패, 취소로 단정하지 않음
    // 이때 tasks를 새로 잠그면 교착이 생길 수 있음. lockTasks에서 잠그지 못한 작업의 상태는 큐 이벤트로 나중에 바꿈
    void cancelPending(long userId, long siteId, String siteOrigin);
}
