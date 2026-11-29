# 서버 자원 사용량 (2차, run 20261129-133926)

앱 서버 m6i.xlarge, 부하 서버 c6i.large, 서울. 시각은 UTC. 바탕 13:44:37 ~ 13:49:40, 버스트 13:50:19 ~ 13:56:20(정점 100배 13:51:20 ~ 13:54:20).

## CloudWatch (5분 평균, 최대. 네트워크는 5분 합계 바이트)

```
## i-0a2c219dc051f088d
CPUUtilization 13:40 avg=45.8 max=72.8
CPUUtilization 13:45 avg=74.9 max=79.1
CPUUtilization 13:50 avg=93.3 max=99.1
CPUUtilization 13:55 avg=82.0 max=83.8
NetworkOut 13:40 avg=1001946.4 max=2299225.0
NetworkOut 13:45 avg=1033311.2 max=1348936.0
NetworkOut 13:50 avg=49320562.8 max=74017598.0
NetworkOut 13:55 avg=1535800.5 max=2366148.0
NetworkIn 13:40 avg=286642121.8 max=939350282.0
NetworkIn 13:45 avg=187560.8 max=281761.0
NetworkIn 13:50 avg=4874142.4 max=7149758.0
NetworkIn 13:55 avg=298266.5 max=422065.0
## i-038be1d4fd6c545c4
CPUUtilization 13:40 avg=3.5 max=15.4
CPUUtilization 13:45 avg=0.8 max=0.9
CPUUtilization 13:50 avg=10.1 max=13.8
CPUUtilization 13:55 avg=1.1 max=1.3
NetworkOut 13:40 avg=146852.8 max=689427.0
NetworkOut 13:45 avg=91794.8 max=111692.0
NetworkOut 13:50 avg=4829955.4 max=7182403.0
NetworkOut 13:55 avg=283495.0 max=398500.0
NetworkIn 13:40 avg=28393155.4 max=141764445.0
NetworkIn 13:45 avg=949905.6 max=1168385.0
NetworkIn 13:50 avg=49254480.8 max=74338077.0
NetworkIn 13:55 avg=1392256.5 max=2208209.0
```

## 컨테이너와 호스트 (docker stats, vmstat, 분마다 최대. CPU 100% = 1코어)

```
## i-0a2c219dc051f088d
13:44 app:222%/0.62G app-lb:0%/0.01G demo:0%/0.01G kafka:15%/0.33G mock-supplier:45%/0.57G prometheus:2%/0.04G redis:38%/0.01G
13:45 app:205%/0.70G app-lb:0%/0.01G demo:0%/0.01G kafka:104%/0.64G mock-supplier:46%/0.90G prometheus:3%/0.04G redis:53%/0.06G
13:46 app:192%/0.71G app-lb:0%/0.01G demo:0%/0.01G kafka:159%/0.86G mock-supplier:35%/0.91G prometheus:5%/0.04G redis:66%/0.09G
13:47 app:262%/0.79G app-lb:0%/0.01G demo:0%/0.01G kafka:20%/0.81G mock-supplier:123%/1.20G prometheus:2%/0.05G redis:67%/0.11G
13:48 app:248%/0.80G app-lb:0%/0.01G demo:0%/0.01G kafka:145%/0.94G mock-supplier:54%/1.22G prometheus:3%/0.04G redis:90%/0.13G
13:49 app:224%/0.83G app-lb:0%/0.01G demo:0%/0.01G kafka:144%/0.99G mock-supplier:27%/1.24G prometheus:2%/0.04G redis:59%/0.15G
13:50 app:204%/0.83G app-lb:1%/0.01G demo:0%/0.01G kafka:120%/0.99G mock-supplier:98%/1.55G prometheus:2%/0.04G redis:99%/0.16G
13:51 app:300%/0.99G app-lb:4%/0.01G demo:0%/0.00G kafka:94%/1.00G mock-supplier:39%/1.55G prometheus:5%/0.04G redis:60%/0.17G
13:52 app:269%/1.10G app-lb:4%/0.01G demo:0%/0.01G kafka:85%/1.00G mock-supplier:154%/1.61G prometheus:3%/0.04G redis:57%/0.18G
13:53 app:244%/1.11G app-lb:4%/0.01G demo:0%/0.00G kafka:92%/0.99G mock-supplier:113%/1.72G prometheus:3%/0.04G redis:60%/0.18G
13:54 app:295%/1.11G app-lb:4%/0.01G demo:0%/0.00G kafka:141%/1.01G mock-supplier:49%/1.79G prometheus:2%/0.04G redis:73%/0.20G
13:55 app:229%/1.11G app-lb:0%/0.01G demo:0%/0.01G kafka:117%/0.99G mock-supplier:116%/1.84G prometheus:2%/0.05G redis:68%/0.24G
13:56 app:252%/1.08G app-lb:0%/0.01G demo:0%/0.00G kafka:5%/0.94G mock-supplier:109%/1.87G prometheus:3%/0.05G redis:70%/0.26G
13:57 app:224%/1.06G app-lb:0%/0.00G demo:0%/0.00G kafka:151%/1.01G mock-supplier:33%/1.87G prometheus:3%/0.04G redis:69%/0.27G
host us,sy,id,wa,free_kb,used_mb,total_mb
13:44 cpu_used_max 97 mem_used_mb 2497 / 15701
13:45 cpu_used_max 92 mem_used_mb 3243 / 15701
13:46 cpu_used_max 92 mem_used_mb 3475 / 15701
13:47 cpu_used_max 79 mem_used_mb 3841 / 15701
13:48 cpu_used_max 88 mem_used_mb 3979 / 15701
13:49 cpu_used_max 95 mem_used_mb 4063 / 15701
13:50 cpu_used_max 97 mem_used_mb 4376 / 15701
13:51 cpu_used_max 100 mem_used_mb 4571 / 15701
13:52 cpu_used_max 100 mem_used_mb 4780 / 15701
13:53 cpu_used_max 100 mem_used_mb 4926 / 15701
13:54 cpu_used_max 99 mem_used_mb 5032 / 15701
13:55 cpu_used_max 99 mem_used_mb 5051 / 15701
13:56 cpu_used_max 91 mem_used_mb 5072 / 15701
13:57 cpu_used_max 88 mem_used_mb 5091 / 15701
0

## i-038be1d4fd6c545c4
host us,sy,id,wa,free_kb,used_mb,total_mb
13:44 cpu_used_max 0 mem_used_mb 575 / 3812
13:45 cpu_used_max 1 mem_used_mb 586 / 3812
13:46 cpu_used_max 0 mem_used_mb 590 / 3812
13:47 cpu_used_max 0 mem_used_mb 597 / 3812
13:48 cpu_used_max 0 mem_used_mb 594 / 3812
13:49 cpu_used_max 1 mem_used_mb 594 / 3812
13:50 cpu_used_max 1 mem_used_mb 574 / 3812
13:51 cpu_used_max 29 mem_used_mb 1194 / 3812
13:52 cpu_used_max 8 mem_used_mb 1412 / 3812
13:53 cpu_used_max 34 mem_used_mb 1498 / 3812
13:54 cpu_used_max 6 mem_used_mb 1535 / 3812
13:55 cpu_used_max 1 mem_used_mb 1541 / 3812
13:56 cpu_used_max 1 mem_used_mb 1537 / 3812
13:57 cpu_used_max 0 mem_used_mb 527 / 3812
0

```

마지막 줄의 0은 앱 로그의 `Cannot assign requested address` 건수(1차에서 연결 고갈의 증상).
