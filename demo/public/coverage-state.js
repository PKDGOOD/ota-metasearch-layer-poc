// 마지막 노출 점검 결과. 리스트 화면이 쓰고 HUD가 읽는다. 화면을 옮겨도 남는다.
let last = null;

export const getLastCoverage = () => last;
export const setLastCoverage = (result) => { last = result; };
