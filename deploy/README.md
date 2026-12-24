# Production Deployment

Target server:

```text
OS: Ubuntu 22.04 LTS 64-bit
Public IP: 120.26.185.124
Install path: /opt/cppkid
Backend profile: prod
Frontend API: http://120.26.185.124/api
```

## Upload Project

From the local machine:

```powershell
git archive --format=zip --output=cppkid-release.zip HEAD
scp cppkid-release.zip root@120.26.185.124:/opt/cppkid-release.zip
```

Extract the archive into a staging directory and deploy the required release files to `/opt/cppkid`. Only committed files are in the archive. Keep the server's own environment files. Exclude local `.tmp`, browser profiles, logs and database dumps from uploads.

## Create MySQL User

On the server:

```bash
mysql
```

```sql
CREATE DATABASE IF NOT EXISTS cppkid_oj DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER IF NOT EXISTS 'cppkid'@'localhost' IDENTIFIED BY 'REPLACE_WITH_SECRET';
ALTER USER 'cppkid'@'localhost' IDENTIFIED BY 'REPLACE_WITH_SECRET';
GRANT ALL PRIVILEGES ON cppkid_oj.* TO 'cppkid'@'localhost';
FLUSH PRIVILEGES;
```

Use the real password from the local ignored `deploy/cppkid.env` file.

Import the current database dump if needed:

```bash
mysql < /opt/cppkid/cppkid_oj.sql
```

## ACGO collector

Stop the old backend and worker while idle before applying the migration. Deploy all three components together. Set `ACGO_COLLECTOR_ACCOUNT` in `deploy/acgo.env` to the public invitation ID of your dedicated account. Never put a password in that field. Existing suffix-based tracking is disabled and archived. Teachers paste their team link in Class Management and create the requested empty group in ACGO. They verify it within 30 minutes and can then delete that group. Only trusted managers should have group creation rights. No administrator approval is needed. Teachers select the class group and enable tracking. Initial activation queues a full class sync. Revoking approval disables existing bindings.

Install Node.js 20+ at `/usr/bin/node`, npm, and Google Chrome on Ubuntu. Copy the whole `scripts/acgo` source directory and the new unit file along with the Java and Vue release. Use separate databases and Chrome profiles for local and production. Back up the existing database first. As root, before starting the new backend, run

```bash
cd /opt/cppkid
mysql -u cppkid -p cppkid_oj < backend/sql/acgo_migration.sql
mysql --default-character-set=utf8mb4 -u cppkid -p cppkid_oj < backend/sql/acgo_incremental_migration.sql
id cppkid-acgo >/dev/null 2>&1 || useradd --system --create-home --home-dir /var/lib/cppkid-acgo --shell /usr/sbin/nologin cppkid-acgo
install -d -o cppkid-acgo -g cppkid-acgo -m 0700 /var/lib/cppkid-acgo
npm ci --ignore-scripts --prefix scripts/acgo
if [ ! -e deploy/acgo.env ]; then
  (umask 077 && printf 'ACGO_WORKER_TOKEN=%s\n' "$(openssl rand -hex 32)" > deploy/acgo.env)
fi
install -m 0644 deploy/cppkid-acgo.service /etc/systemd/system/cppkid-acgo.service
systemctl daemon-reload
systemctl enable --now cppkid-acgo
systemctl restart cppkid-acgo
curl -fsS --retry 5 --retry-connrefused http://127.0.0.1:18766/health
```

The worker only needs read access to its own code and dependencies, traversal of their parent directories, and write access to its private home. Keep `deploy/acgo.env` readable only by root. Both units load it through systemd. If using a customized backend unit, merge the new `EnvironmentFile`, `Wants` and `After` entries and restart the backend. Do not publish port 18766 or proxy it in Nginx.

For initial sign-in and renewal, use a trusted graphical session on the server that allows Chrome to run as `cppkid-acgo`. A text-only SSH or VNC terminal cannot display the login window. In that session run the following as the collector user, with `HOME=/var/lib/cppkid-acgo`.

```bash
cd /opt/cppkid/scripts/acgo
export ACGO_CHECK_TEAM_ID=YOUR_NUMERIC_TEAM_ID
node collect.mjs --login
# Sign in manually, verify the team groups and close the dedicated window.
node collect.mjs --check
```

Check for `ready` before requesting a manual capture in the class page. The worker health endpoint only checks the process. ACGO may expire or restrict sessions. Do not copy credentials or personal browser profiles between machines. Use one worker and one backend per database. Logs are available via `journalctl -u cppkid -u cppkid-acgo`.

### Incremental collection upgrade

Stop the backend and worker when idle and back up MySQL 8. For an existing installation with team bindings, run the following in order from the project root before restarting. New installations using the full updated schema already have these tables.

```bash
mysql --default-character-set=utf8mb4 -u cppkid -p cppkid_oj < backend/sql/acgo_papers_migration.sql
mysql --default-character-set=utf8mb4 -u cppkid -p cppkid_oj < backend/sql/acgo_incremental_migration.sql
```

The second script reads the existing accepted-submission archive and exam snapshots. It copies records with their original IDs, splits team-private homework from personal records, and seeds completion dates only for known sources. The old tables remain available for reports. Missing coverage, including a student absent from legacy exam results, requires a first scan. Install the Java, Vue and entire worker directory together. The new worker returns deltas, so mixed versions are unsupported. Roll back with the matching backup and previous application components.

Use one backend and worker per database. Verify both the approved group and the search page at https://www.acgo.cn/practice/search in the dedicated account. Test one small class before enabling additional classes. Verify one known submission and one paper, then confirm a second incremental run does not request already completed sources. 查看 opens the original ACGO paper and may require the viewer to sign in separately.

- At 00:00 Asia/Shanghai, collect accepted exercises and team homework. At 02:00, collect only GESP and CSP-J/S. The paper switch follows practice tracking until explicitly changed. Queue times are start targets. Tasks share one Chrome profile.
- The first run reads history up to the end of yesterday. Later runs read from each source's last completed day through yesterday. Daily reports are automatically scheduled for up to seven missed dates. Older missing daily reports can be requested by date. The history cursor can catch up longer gaps. No weekly full scan runs.
- A day with no submissions advances that source's cursor. A failed source keeps its previous cursor. Automatic retries wait 15 and 60 minutes. For grade corrections or late work, use the selected date and optionally one student. A deliberate full-history action remains available. If a ranking has passed its statistics cutoff, its post-cutoff snapshot can be reused while the assignment metadata is unchanged. Date repair bypasses that cache.
- A daily roster belongs to the immutable class binding. Personal and exam cursors are shared by ACGO ID, homework by team and ID. After a membership change, refresh the roster to remove departed members immediately. Rebinding creates a different namespace.
- In 超级管理员 → ACGO 采集监控, review requests, cache reuse, class timestamps, recent jobs and the queue. Request counts cover browser requests to ACGO per instrumented task. Writes count processed source rows, including corrections. A batch spanning several groups uses its first binding for the log entry. Browser request counts are distinct from logical page queries. Only the latter have a minimum configured interval.
- Default pacing is 2.5 seconds per query, 4 seconds between students, and 45 seconds of rest per 20 students in a task. Changes apply to the next task. Pause lets the current task finish. Renew an expired login manually before resuming. HTTP 429 imposes at least an hour of cooldown and honors longer Retry-After intervals.

## Backend

The production Spring Boot profile is configured in:

```text
backend/src/main/resources/application-prod.yml
```

Runtime secrets and server paths are read from:

```text
/opt/cppkid/deploy/cppkid.env
```

Before deploying the pet feature to an existing database, run `backend/sql/pet_migration.sql` once. Set `PET_DIR` to a persistent, backed-up directory and `DEEPSEEK_API_KEY` in the environment file. Create the pet asset directory before starting the service.

Build the backend:

```bash
cd /opt/cppkid/backend
mvn clean package -DskipTests
```

Install and start the service:

```bash
mkdir -p /opt/cppkid/judge-work
mkdir -p /opt/cppkid/pet-assets
cp /opt/cppkid/deploy/cppkid.service /etc/systemd/system/cppkid.service
systemctl daemon-reload
systemctl enable --now cppkid
systemctl restart cppkid
systemctl status cppkid
```

Check locally on the server:

```bash
curl http://127.0.0.1:8080/api/health
```

## Frontend

The production build uses:

```text
frontend/.env.production
```

Build the frontend:

```bash
cd /opt/cppkid/frontend
npm install
npm run build
```

## Nginx

Install the provided config:

```bash
cp /opt/cppkid/deploy/nginx-cppkid.conf /etc/nginx/sites-available/cppkid
ln -sfn /etc/nginx/sites-available/cppkid /etc/nginx/sites-enabled/cppkid
nginx -t
systemctl reload nginx
```

Visit:

```text
http://120.26.185.124/
```

Recommended public ports: `22`, `80`, `443`.
Keep `3306`, `6379`, and `8080` closed to the public Internet.
