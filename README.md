# 题屿 · Tiyu Problem Isle

面向 C++ 入门教学的在线评测与课堂练习平台。教师可组织班级、题目和比赛；学生可编写、测试并提交 C++17 程序；超级管理员负责账号、课程内容、站点设置和互动宠物。

## 功能概览

| 角色 / 模块 | 主要能力 |
| --- | --- |
| 学生 | 参加比赛、查看题目与提示、提交代码、查看评测结果和排行榜；按课次学习已分配的课后内容。 |
| 教师 | 管理自己创建的学生与班级、题目、测试点、提示、比赛和提交记录；为学生逐课分配学习类别及宠物使用权限。 |
| 超级管理员 | 管理教师账号、班级类型和课次内容、站点公告、注册开关、在线会话与宠物资料。 |
| 代码可视化 | 在浏览器中解析并解释教学用 C++ 子集，逐步展示变量、调用栈、数组、循环和输入输出。 |
| 互动宠物 | 提供动画、拖拽和聊天；宠物由管理员发布，再由教师发放给学生。 |

在线评测使用 Redis 队列调度任务，并在 Docker `gcc:13` 环境中编译、运行 C++17 代码。代码可视化是独立的浏览器端教学解释器，不等同于完整 C++ 编译器，也不会把可视化代码发送给评测容器。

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
```

## 本地运行

### 环境要求

- JDK 17、Maven 3.8+
- Node.js 18+、npm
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

### 管理员首次登录

开发配置在数据库中没有超级管理员时会引导创建 `superadmin`，默认密码见 `application.yml`。这只适合本地开发。生产环境请通过 `SUPER_ADMIN_ENABLED`、`SUPER_ADMIN_USERNAME` 和 `SUPER_ADMIN_PASSWORD` 设置一次性引导账号，创建完成后关闭引导开关。生产配置默认不自动创建管理员。

## 数据库升级

升级已有数据库前先停止后端并备份数据库，以及 `VIDEO_DIR`、`PET_DIR` 中的已上传文件。以下迁移脚本仅执行尚未应用的部分，每个脚本只执行一次，顺序如下：

1. `backend/sql/super_admin_migration.sql`：管理员、会话与站点管理。
2. `backend/sql/teaching_migration.sql`：班级类型和课后内容。
3. `backend/sql/lesson_student_tier_migration.sql`：学生的逐课学习类别。
4. `backend/sql/pet_migration.sql`：宠物资料和发放记录。
5. `backend/sql/exam_video_migration.sql`：赛考视频类型、年份、名称及文件记录。视频文件存放在现有的 `VIDEO_DIR` 中。

例如，在仓库根目录执行单个迁移：

```bash
mysql -u root -p cppkid_oj < backend/sql/pet_migration.sql
```

若某项功能已迁移过，跳过对应脚本；不要重复执行。迁移前应核对数据库当前结构。旧学生账号的归属、课次类别转换及宠物初始化细节见 [backend/README.md](backend/README.md)。新安装只需导入最新 `schema.sql`。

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

## 相关文档

- [前端说明](frontend/README.md)
- [后端说明](backend/README.md)
- [生产部署](deploy/README.md)
