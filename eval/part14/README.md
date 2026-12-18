# Part 14 复测说明

仅使用测试夹具、临时容器和模拟模型，不需要正式账号或供应商密钥。运行前先准备 JDK 21、Maven 离线依赖与 Docker Desktop，确保容器可用 host.docker.internal 访问宿主机回环服务。需要本地镜像 readin-postgres:pg17-pgroonga、rabbitmq:4.1-management、grafana/k6:1.2.3 和 pgvector/pgvector:pg17。首次运行前可用仓库 infra/postgres/Dockerfile 构建数据库镜像。

### 命令

重构复测只使用一次 `-Dpart14.label=rebuild`，不要与下面的历史示例连续运行。该轮测试显式锁定 Hikari 20、入口并发 64、队列 192（测试资源会覆盖生产配置），另统计 429 和超时，均包含在 invalid 中。历次结果独立保留，不能把单轮短测视作稳态容量。

从 backend 目录执行：

~~~powershell
.\mvnw.cmd -o -q "-Dtest=Part14LoadIT" "-Dpart14.run=true" "-Dpart14.label=optimized" test
~~~

结果落在 backend/target/part14-optimized.json。label 只用于命名，不能切换业务实现。对照组需用 915f09d 在单独工作树运行，命名 baseline。不要同时编译同一工作树或同时压两个版本。首次调试时，回收夹具错误地将完成记录改为 PENDING，被数据库约束拒绝。已改为创建真实待处理轮次并模拟租约过期，该次调试不入表。

从仓库根目录执行：

~~~powershell
node eval/part14/paired.mjs
node eval/part14/verify.mjs
~~~

paired 单独创建无网络、无端口、无挂载的临时容器，强制通用查询计划，交替执行两种绑定表达式并核对前五个 ID。verify 只验证仓库归档数据的一致性，不启动服务。普通 CI 不执行需显式授权参数的负载实验。

### 方法和限制

- Spring Boot 随机回环端口、真实 JWT 与数据库、真实选段解释 SSE。仅替换模型路由、Embedding 和对象读取。虚拟读者的临时令牌由测试经 stdin 提供，不写入结果。k6 每虚拟用户顺序完成 3 次请求，不使用开放到达率模型。输出三段短文本，首段标称 120 ms，后两段间隔 40 ms。
- P95/P99 取 k6 http_req_duration，是整个请求的 HTTP 时间，不是首字。吞吐量按完成数除以 k6 本轮时长计算，不等于模型能力或饱和稳态上限。峰值每 25 ms 采样 JVM 堆和 Hikari 连接池；CPU 为该轮应用进程累计 CPU 毫秒，不包括容器。
- RabbitMQ 24 本合成书、单消费者、每批模拟嵌入延迟 30 ms，测量从投递到全部 READY；这不是生产文件上传吞吐。故障实验在临时库内令 80 个待处理请求过期后同步执行一次恢复，不包含等待租约过期的时间。
- 检索在 1,000、10,000 切片两档各测 20 条不同向量，另有 2 次预热。向量维度 1536，固定随机种子，查询向量来自不可见后半本，结果仅允许前半本。词法与混合调用实际 MyBatis mapper；精准和近似使用独立 SQL 以便核对 Top-5。各耗时数组按中位数和 P95 排列。
- baseline 的近似候选实际没有走 HNSW，不能把它的 1.0 当作 ANN 召回率。optimized 仅对诊断查询设置 enable_sort=off 并检查计划，生产不强制该选项。每个版本只做一轮阶梯扫描，应保留噪声与负结果。

[归档报告](../results/part14-load-v1.md) · [汇总数据](../results/part14-load-v1.json)
