# 题屿 · Tiyu Problem Isle

面向 C++ 入门教学的在线评测与课堂练习平台。学生可以学习课程、参加比赛、提交 C++17 程序。教师可以组织课堂练习，还能按班级查看 ACGO 课外练习和团队作业的通过情况。

[班级练习统计](#acgo-班级练习统计) · [本地运行](#本地运行) · [数据库升级](#数据库升级) · [生产部署](deploy/README.md)

## 功能概览

| 角色 / 模块 | 主要能力 |
| --- | --- |
| 学生 | 参加比赛、查看题目与提示、提交代码、查看评测结果和排行榜；按课次学习已分配的课后内容。 |
| 教师 | 管理自己创建的学生与班级、题目、测试点、提示、比赛和提交记录；为学生逐课分配学习类别及宠物使用权限。 |
| 超级管理员 | 管理教师账号、班级类型和课次内容、站点公告、注册开关、在线会话与宠物资料。 |
| ACGO 练习统计 | 教师自助绑定团队和分组，按上课日、指定日期或全部历史查看通过题目、知识点和提交记录。 |
| 赛考视频解析 | 超级管理员维护视频，教师和学生按类型、年份筛选观看。 |
| 代码可视化 | 在浏览器中解析并解释教学用 C++ 子集，逐步展示变量、调用栈、数组、循环和输入输出。 |
| 互动宠物 | 提供动画、拖拽和聊天；宠物由管理员发布，再由教师发放给学生。 |

在线评测使用 Redis 队列调度任务，并在 Docker `gcc:13` 环境中编译、运行 C++17 代码。代码可视化是独立的浏览器端教学解释器，不等同于完整 C++ 编译器，也不会把可视化代码发送给评测容器。

## ACGO 班级练习统计

本地和服务器运行同一套 Spring Boot 调度器、MySQL 任务表及 Node.js 采集服务。教师在「班级管理 → 班级详情 → 学生额外做题情况」里自行开关。班级尾号仅用于推荐。教师自助绑定团队，支持多对多关联，无需管理员审核。

1. 管理员在后端设置 `ACGO_COLLECTOR_ACCOUNT` 为采集账号公开名称或 ID，勿填写密码。未配置时由管理员另行提供。
2. 教师邀请该账号加入团队，授予成员、作业排行及提交明细的查看权限，在「班级管理 → ACGO 团队」粘贴团队链接并获取验证分组名。
3. 教师在 ACGO 新建同名空分组，30 分钟内点击「验证并绑定」。成功后即可删除验证分组。请确保仅可信的团队管理人员可在 ACGO 创建分组。解除绑定后相关班级停止采集，原数据留库。
4. 教师在「班级列表 → 关联分组」选择团队和分组，确认绑定后开启采集。首次开启会将全班历史加入队列。切换绑定创建独立数据范围。旧版尾号绑定升级时停用，旧数据留库，不直接迁给申请人。

### 教师查看入口

进入「班级管理 → 班级详情 → 学生额外做题情况」。每个班级可以选择不同的起始星期，无需关联两站的学生账号。

| 视图 | 用途 |
| --- | --- |
| 本期做题情况 | 默认视图。选择上课日，查看从上一次上课日零点到最近抓取时间的汇总。设置按班级保存，默认周一。 |
| 按日查看 | 查询已结束日期的日报，查看采集进度、缺失来源和重试时间，也可手动补抓。 |
| 全部历史 | 刷新成员名单，按备注、昵称或 ACGO ID 搜索。新生加入后，点击该行「抓取全部」即可单独补抓。全员按钮始终处理整个班级。 |

例如，班级选择周三，周五打开统计且最新记录抓取于周五 08:00，页面汇总本周三 00:00 至周五 08:00 的通过记录。如果最后抓取日恰好是周三，则从上周三零点算起。所有时间使用北京时间，每名学生显示自己的最后抓取时间。刷新统计直接读取数据库。

### 题目、知识点与代码

- 在本期或全部历史中点击学生右侧的「题目与知识点」，按日期或知识点筛选。个人练习来自学生账号的「练习记录」，团队作业来自可见作业排行及提交明细。只统计通过记录，同一提交按提交 ID 合并，同一题多次通过只算一道题。
- 优先使用记录自带的知识点，缺失时查询 [ACGO 题库](https://www.acgo.cn/problemset)。无法可靠匹配时显示「未匹配」。一道题可计入多个知识点，题数仅反映练习覆盖情况。
- 点击题名在新标签页打开 ACGO。个人练习定位到具体提交，作业打开该学生在对应作业中的题目提交页。多个版本可按提交时间选择。查看代码需要教师在自己的浏览器中登录有权限的 ACGO 账号。
- 作业名称取自团队作业列表。旧记录可通过单人全量补抓更新作业名称，旧日报需补抓对应日期。来源未读到或本期未更新时，不能将缺失值当作零提交。

### 自动同步与数据保存

- 每天北京时间 00:00 同步已开启的班级并生成昨日日报。启动及每个整点检查启用后最近 7 天的缺失任务。同团队、同日期的到期班级共用一次作业扫描。
- 增量同步重读最近三个完整自然日及当天的个人记录，核对全部作业排行，复用较早且排行提交编号未变的通过明细。每周一凌晨同步周日数据时全量核对，新成员首次采集也会读取全部历史。知识点缓存 30 天。
- 每套数据库运行一套后端和采集服务。任务串行执行，单次最长 4 小时。日报临时失败或部分完成时，分别在 5、15 分钟后重试，最多共 3 次。登录失效或配置异常时请先修复再补抓。服务所在电脑关机或休眠时无法采集。
- MySQL 的 `acgo_pass_member` 按绑定范围和成员保存汇总及明细，重复抓取不会累加，来源缺失时保留上次的完整结果。全量历史任务逐人保存，中断后可重新发起。超级管理员可在「ACGO 团队管理」独立查看和手动更新已绑定团队的全部成员。

## 技术栈

- 前端：Vue 3、TypeScript、Vite、Element Plus、Pinia、Monaco Editor、PixiJS。
- 代码可视化：Tree-sitter C++、Web Worker、教学 AST、GSAP。
- 后端：Spring Boot 3.3、JDK 17、MyBatis-Plus、MySQL 8、Redis、JWT 与服务端会话。
- 判题：Docker、`gcc:13`。

## 目录结构

```text
backend/      Spring Boot API、判题服务、数据库脚本
frontend/     Vue 前端、代码可视化、互动宠物
deploy/       systemd、Nginx 和生产环境配置示例
scripts/      Windows 本地开发启动脚本及素材构建脚本
scripts/acgo/ ACGO 采集服务、浏览器登录工具及测试
```

## 本地运行

### 环境要求

- JDK 17、Maven 3.8+
- Node.js 20+、npm，使用 ACGO 采集还需安装 Chrome
- MySQL 8、Redis
- Docker（使用在线评测时需要），以及可用的 `gcc:13` 镜像

### 1. 初始化数据库

新安装直接导入 [backend/sql/schema.sql](backend/sql/schema.sql)。该脚本会创建并选择 `cppkid_oj` 数据库。

```bash
mysql -u root -p < backend/sql/schema.sql
```

在 PowerShell 中可使用 MySQL 的 `source` 命令：

```powershell
$schema = (Resolve-Path .\backend\sql\schema.sql).Path.Replace('\', '/')
mysql -u root -p --execute="source $schema"
```

已有数据库的升级方法见下方“数据库升级”。不要在已有数据的库中重新导入完整建库脚本。

### 2. 配置并启动服务

确认 MySQL 和 Redis 已启动。开发环境的数据库、Redis、JWT 和管理员引导配置位于 [application.yml](backend/src/main/resources/application.yml)；请按本机环境修改，且不要将真实密码提交到仓库。

分别在两个终端启动后端和前端：

```bash
cd backend
mvn spring-boot:run
```

```bash
cd frontend
npm ci
npm run dev
```

默认地址：前端 <http://127.0.0.1:5173/>；后端 <http://localhost:8080/>；健康检查 <http://localhost:8080/api/health>。前端开发 API 地址由 [frontend/.env.development](frontend/.env.development) 中的 `VITE_API_BASE_URL` 指定。

Windows 还可复制 [scripts/local.env.example.ps1](scripts/local.env.example.ps1) 为被 Git 忽略的 `scripts/local.env.ps1`，按本机路径修改后运行：

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\dev.ps1
```

停止这些脚本启动的服务：

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\stop-dev.ps1
```

### 配置 ACGO 采集服务

安装 Node.js 20+ 和 Chrome。已有数据库执行 [acgo_migration.sql](backend/sql/acgo_migration.sql)，旧版采集功能也需执行一次。新库可使用 `backend/sql/schema.sql`。在项目根目录使用 PowerShell 运行：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\dev.ps1
$env:ACGO_CHECK_TEAM_ID = '替换为团队数字ID'
npm.cmd run login --prefix scripts/acgo
```

在专用 Chrome 窗口里自行登录能查看指定团队的 ACGO 账号，确认成员分组可见后关闭该窗口。运行 `npm.cmd run check --prefix scripts/acgo`，看到 `ready` 后即可手动抓取。登录失效时重复登录和检查。检查只验证分组可见性。首次登录需要图形桌面，日常采集使用无头 Chrome。专用配置保存在当前用户主目录下的 `.cppkid-acgo`，请勿提交或分享。设置 `ACGO_CHROME` 或 `ACGO_PROFILE` 时，登录、检查和服务须使用相同的系统账号和环境变量。

`dev.ps1` 启动本地采集服务并在 `.tmp/acgo-worker.key` 生成连接密钥。服务只监听 `127.0.0.1:18766`，无需开放公网端口。健康检查 `http://127.0.0.1:18766/health` 仅说明服务正在运行。手动运行前后端时，采集服务和 Java 必须使用相同的 `ACGO_WORKER_TOKEN` 和 `ACGO_WORKER_PORT`。通过 `scripts/stop-dev.ps1` 一并停止。云端使用 [systemd 部署说明](deploy/README.md#acgo-collector)，两端分别登录，分别保存数据。

### 管理员首次登录

开发配置在数据库中没有超级管理员时会引导创建 `superadmin`，默认密码见 `application.yml`。这只适合本地开发。生产环境请通过 `SUPER_ADMIN_ENABLED`、`SUPER_ADMIN_USERNAME` 和 `SUPER_ADMIN_PASSWORD` 设置一次性引导账号，创建完成后关闭引导开关。生产配置默认不自动创建管理员。

## 数据库升级

升级已有数据库前先停止后端并备份数据库，以及 `VIDEO_DIR`、`PET_DIR` 中的已上传文件。按顺序核对数据库结构，执行尚未应用的迁移。使用旧版 ACGO 采集的环境需先确认任务空闲、停止采集服务，再执行第 6 项。

1. `backend/sql/super_admin_migration.sql`：管理员、会话与站点管理。
2. `backend/sql/teaching_migration.sql`：班级类型和课后内容。
3. `backend/sql/lesson_student_tier_migration.sql`：学生的逐课学习类别。
4. `backend/sql/pet_migration.sql`：宠物资料和发放记录。
5. `backend/sql/exam_video_migration.sql`：赛考视频类型、年份、名称及文件记录。视频文件存放在现有的 `VIDEO_DIR` 中。
6. [backend/sql/acgo_migration.sql](backend/sql/acgo_migration.sql) 更新团队绑定、任务队列、日报、通过记录、知识点缓存和班级统计起点。已有旧版 ACGO 表也需执行本次迁移。旧尾号绑定会停用，教师需重新绑定团队和分组。

例如，在仓库根目录升级 ACGO 数据表：

```bash
mysql -u root -p cppkid_oj < backend/sql/acgo_migration.sql
```

其他功能已完成的迁移可跳过。旧学生账号的归属、课次类别转换及宠物初始化细节见 [backend/README.md](backend/README.md)。新安装只需导入最新 `schema.sql`。

## 代码可视化范围

可视化页面在浏览器的 Web Worker 中完成语法校验、教学 AST 转换和解释执行，并生成逐步状态快照。支持变量与赋值、算术和比较、条件与循环、一维及二维数组、字符串、`cin` / `cout`、简单函数调用和 `return`。内置函数包括 `sort`、`swap`、`strlen`，以及 `pow`、`ceil`、`floor`、`abs`、`fabs`、`sqrt`。运行控制支持单步、播放、暂停、回退、重置和调速。

该解释器只支持上述教学子集。完整 C++17 程序请使用题目页面的在线评测功能。前端对数组规模、循环次数、调用深度、总步骤和执行时间设有限制，以防演示代码长时间运行。

## 配置与数据

生产环境变量示例位于 [deploy/cppkid.env.example](deploy/cppkid.env.example)，包括 MySQL、Redis、JWT、判题工作目录、视频目录、宠物目录和 DeepSeek 配置。`DEEPSEEK_API_KEY` 仅用于宠物聊天；不配置时其他功能仍可使用。上传的视频和宠物图片存储在服务端持久目录，需要与数据库一起备份。

宠物聊天上下文由浏览器按用户和宠物分别保留最近 20 条消息，页面刷新或退出登录后消失；后端不持久化聊天记录。仓库中的宠物素材不会自动成为已发布宠物，仍需由管理员上传并发布。

生产部署的服务、反向代理和环境配置步骤见 [deploy/README.md](deploy/README.md)。请根据实际域名、服务器地址和目录调整示例配置。

## 构建与检查

```bash
cd frontend
npm ci
npm run build
```

```bash
cd backend
mvn test
```

在仓库根目录运行采集服务的离线测试：

```bash
npm ci --ignore-scripts --prefix scripts/acgo
npm test --prefix scripts/acgo
```

后端 MySQL 集成测试使用临时表。仅在已迁移的本地测试环境中配置 `ACGO_TEST_MYSQL_USER` 和 `MYSQL_PWD`，未配置时会跳过相应测试。

## 相关文档

- [前端说明](frontend/README.md)
- [后端说明](backend/README.md)
- [生产部署](deploy/README.md)
