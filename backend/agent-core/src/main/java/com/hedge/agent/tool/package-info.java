/**
 * A 담당: 도구 네 개(search, read, act, ask)의 규격과 검색.
 * 이 패키지의 코드가 규격의 원본. 신청이나 예약 같은 특정 페이지의 내용은 넣지 않음.
 *
 * <pre>
 * 도구    입력        성공 결과       실행하는 곳
 * search  SearchCall  SearchResults   서버
 * read    ReadCall    Page            url이 있으면 서버, 없으면 폰
 * act     ActCall     Page            폰
 * ask     AskCall     UserReply       채팅
 * </pre>
 */
package com.hedge.agent.tool;
