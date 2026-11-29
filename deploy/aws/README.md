# MVP AWS 측정 스크립트

AWS CLI 스크립트로 서버 둘을 띄워 앱 1대의 N1 응답 시간과 100배 버스트를 재고, 지운다. 설계와 미룬 것은 [docs/deploy-design.md 13절](../../docs/deploy-design.md). 정식 IaC로 가기 전의 임시 경로다.

| 서버 | 기본 크기 | 하는 일 |
| --- | --- | --- |
| `app` | `m6i.xlarge` (4 vCPU 16GiB) | `deploy/compose.yaml` 전체와 `demo` 프로파일, 숙소 5천 |
| `load` | `c6i.large` (2 vCPU 4GiB) | k6 |

## 실행 전에 준비할 것

1. **AWS 자격 증명**: 로컬 `aws` CLI가 쓸 단기 자격 증명(SSO 등). 저장소에 키를 넣지 않는다.
2. **인스턴스 프로파일**: `AmazonSSMManagedInstanceCore` 정책이 붙은 역할의 인스턴스 프로파일 하나를 미리 만든다. 이름을 `INSTANCE_PROFILE`로 준다. 스크립트는 IAM 리소스를 만들지 않는다.
3. **vCPU 한도**: 두 서버에 합쳐 6 vCPU(온디맨드 Standard)가 필요하다. 새 계정은 한도가 낮을 수 있으니 해당 지역의 Running On-Demand Standard 한도를 확인한다.
4. **기본 VPC**가 있는 지역을 고른다. 없으면 `SUBNET_ID`를 준다(보안 그룹도 그 서브넷의 VPC에 만들어야 하므로 기본 VPC를 권한다).
5. **커밋이 푸시되어 있어야 한다.** 서버가 공개 저장소를 클론해 `COMMIT`(기본 `origin/main`)으로 고정한다. 측정하려는 코드가 `main`에 없으면 `COMMIT`을 따로 준다.
6. 로컬에 `aws`(v2), `k6`(버전을 서버에 같이 설치), `curl`. 서버 쪽에서 GitHub 릴리스의 k6 파일 주소가 맞는지(`K6_VERSION`) 첫 실행 전에 확인한다.

### 필요한 권한(최소 목록)

실행하는 사람의 권한이다. 가능하면 `project=metasearch-layer` 태그 조건을 건다.

- EC2: `RunInstances`, `CreateTags`, `TerminateInstances`, `CreateSecurityGroup`, `AuthorizeSecurityGroupIngress`, `DeleteSecurityGroup`, `Describe{Instances,Vpcs,Subnets,SecurityGroups,Volumes}`
- IAM: `PassRole` (위 인스턴스 프로파일의 역할 하나에만)
- SSM: `SendCommand`, `GetCommandInvocation`, `DescribeInstanceInformation`, `GetParameter` (`/aws/service/canonical/*`, AMI 조회용)

## 명령 순서

```bash
cd deploy/aws
export AWS_REGION=<지역> INSTANCE_PROFILE=<프로파일 이름>
# 선택: APP_TYPE, LOAD_TYPE, TTL_MINUTES(기본 240, 30 ~ 480), COMMIT, REPO_URL, ALLOW_CIDR, K6_VERSION

DRY_RUN=1 ./up.sh && DRY_RUN=1 ./measure.sh && DRY_RUN=1 ./down.sh   # 먼저 명령만 확인. aws를 부르지 않는다

./up.sh                    # 서버 둘과 보안 그룹. 끝나면 RUN_ID와 데모 주소를 출력(설치에 10 ~ 20분)
RUN_ID=<출력된 값> ./measure.sh   # k6 두 단계와 Prometheus 질의. results/aws-<시각>/에 저장
# (스크린샷, 아래)
RUN_ID=<출력된 값> ./down.sh      # 지우고 verify-clean
```

`up.sh`가 중간에 실패하면 만든 것이 남을 수 있다. `./down.sh`는 `project` 태그가 붙은 것을 모두 지우므로(RUN_ID로 좁힐 수 있다) 언제 돌려도 된다.

## 안전 장치

- 들어오는 규칙은 **실행하는 사람의 IP /32**(기본은 `checkip.amazonaws.com`로 얻은 값)의 8080, 8088과 서버 둘 사이(같은 보안 그룹) 통신뿐이다. SSH 포트와 키 쌍이 없고 접속은 SSM이다. `up.sh`는 /24보다 넓은 범위를 거부하고, 만든 뒤 공개 범위가 예상과 같은지 읽어 확인한다.
- 서버는 user-data의 `shutdown -h +<TTL_MINUTES>`와 `--instance-initiated-shutdown-behavior terminate`로 스스로 꺼지고 삭제된다. 루트 디스크는 함께 삭제된다. 보안 그룹은 `down.sh`가 지운다.
- 만드는 리소스는 서버 둘, 볼륨 둘, 보안 그룹 하나뿐이다(NAT, 로드밸런서 없음). 모두 `project`, `run-id`, `ttl` 태그가 붙는다.
- 이 MVP에는 서버 안 송신 제한이 없다(설계 7.1의 1층). 들어오는 트래픽이 막혀 있어 송신은 설치용뿐이다.

## 결과

`results/aws-<시각>/`(git이 무시한다)에 단계(`baseline`, `burst`)마다 다음이 저장된다.

- `k6-<단계>.json`, `k6-<단계>.log`: k6 요약과 끝부분 로그
- `<단계>-list.json`, `-list_nowait`, `-detail`, `-partner`: N1의 히스토그램 버킷(`le`별 개수, 단계 시간 창의 증가분). 08 문서 6.4대로 `le="0.3"` 개수 ÷ `le="+Inf"` 개수로 비율을 계산한다. 상세는 `refetched` 라벨별
- `<단계>-calls_on_browse`(0이어야 한다), `-gateway_calls_rate`, `-sync_calls_rate`, `-mock_requests_rate`: 공급사 호출률
- `environment.json`, `ping.txt`, `commit.txt`: 서버 크기, 서버 간 지연, 커밋

판정은 자동으로 하지 않는다. 시간 창은 단계가 끝난 시각 기준이라 몇 초의 오차가 있고, 버스트 단계의 창에는 앞 단계의 끝이 조금 섞일 수 있다.

## 스크린샷 순서

`measure.sh`가 끝나면 서버가 아직 살아 있다(TTL이 끝나기 전). 실행한 머신의 브라우저에서 한다.

1. `http://<app 공인 IP>:8088/` 데모 홈과 리스트, 상세 화면을 찍는다.
2. 호출 계기판 화면을 찍는다. 부하가 끝난 뒤라 변화가 안 보이면 데모에서 리스트를 몇 번 새로 불러 호출이 오르는 모양을 같이 찍는다.
3. 다 찍은 뒤 바로 `./down.sh`를 돌린다.

## 비용 추정

가정은 설계 7.2와 같다. 서버 둘이 시간당 약 0.3 달러이고, 설치(10 ~ 20분), 측정(약 15분), 스크린샷을 합쳐 2 ~ 3시간이면 1 달러 안팎이다. 지우는 것을 잊어도 TTL(기본 4시간)에 끝나므로 5 달러 안팎이 상한이다. 실제 단가는 지역마다 다르니 첫 실행 전에 확인한다.

## 손으로 만든 것과 지우는 명령

스크립트(`up.sh`/`down.sh`)가 만들고 지우는 서버와 보안 그룹 말고, 처음 한 번 손이나 CLI로 만든 것이다. 모두 `project=metasearch-layer` 태그가 붙어 있다. 정식 배포로 가면 역할과 프로파일은 IaC로 옮긴다. 실행용 IAM 사용자는 IaC를 돌릴 권한 자체라 IaC 밖에 둔다.

| 리소스 | 이름 | 만든 방법 |
| --- | --- | --- |
| IAM 사용자 | `metasearch-layer`(`AdministratorAccess`) | 콘솔 |
| 액세스 키 | 위 사용자의 키 하나 | 콘솔. 로컬 `~/.aws/credentials`의 기본 프로필 |
| IAM 역할 | `metasearch-layer-ssm`(`AmazonSSMManagedInstanceCore`) | CLI |
| 인스턴스 프로파일 | `metasearch-layer-ssm` | CLI |

측정이 끝나면 `./down.sh`로 서버를 지운 뒤 아래 순서로 지운다. 사용자는 루트나 다른 관리자 계정으로 지운다(자기 자신은 지울 수 없다).

```sh
aws iam remove-role-from-instance-profile --instance-profile-name metasearch-layer-ssm --role-name metasearch-layer-ssm
aws iam delete-instance-profile --instance-profile-name metasearch-layer-ssm
aws iam detach-role-policy --role-name metasearch-layer-ssm --policy-arn arn:aws:iam::aws:policy/AmazonSSMManagedInstanceCore
aws iam delete-role --role-name metasearch-layer-ssm
# 콘솔(루트): IAM → 사용자 → metasearch-layer → 액세스 키 삭제 → 사용자 삭제
```
