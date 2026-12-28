# 课题项目打分系统 API 文档（历史版本）

> 本页保留早期前端对接示例。当前请求参数与返回类型请查阅 [OpenAPI 快照](api/openapi.json)，登录、业务错误、附件下载与教师评分见 [API 指南](api/README.md)。下文的 `/api/v1` 是代理前缀，直连 Java 时需去掉。

## 文档说明

- 基础路径：`/api/v1`
- 数据格式：请求/响应均为 JSON
- 状态码：
  - 200：请求成功
  - 400：参数错误
  - 401：未授权/Token 失效
  - 403：权限不足
  - 404：资源不存在
  - 500：服务器内部错误
- 通用响应格式：
  ```json
  {
    "code": 200,
    "message": "操作成功",
    "data": {}
  }
  ```

## 1. 认证模块

### 1.1 登录

- **接口地址**：`/auth/login`
- **请求方式**：POST
- **请求参数**：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
        {
          "menuCode": "scoring",
          "path": "/scoring",
          "routeName": "scoringRoot",
          "title": "评分中心",
          "icon": "EditPen",
          "hidden": false,
          "children": [
            {
              "menuCode": "scoring-list",
              "path": "/scoring/list",
              "routeName": "scoringList",
              "title": "评分条目",
              "icon": "List",
              "hidden": false,
              "componentCode": "normal-scoring-list",
              "children": []
            },
            {
              "menuCode": "scoring-project",
              "path": "/scoring/:projectId",
              "routeName": "projectScoring",
              "title": "项目打分",
              "icon": "Edit",
              "hidden": true,
              "componentCode": "normal-project-scoring",
              "children": []
            },
            {
              "menuCode": "scoring-groups",
              "path": "/scoring/groups",
              "routeName": "scoringGroups",
              "title": "评分分组",
              "icon": "Connection",
              "hidden": false,
              "componentCode": "normal-scoring-groups",
              "children": []
            }
          ]
        },
  | username | string | 是 | 用户名 |
  | password | string | 是 | 密码 |
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "登录成功",
    "data": {
      "token": "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9...",
      "refreshToken": "b9f5e3c7f7c24c8a9c10d3d0bcd12c7c",
      "sid": "7d2f7b72a6d7467e8b1d2e9b46b9e1a1",
      "expireTime": "2026-04-28 12:00:00",
      "userInfo": {
        "id": 1,
        "username": "admin",
              "componentCode": "admin-project-list",
              "children": [
                {
                  "menuCode": "admin-project-edit",
                  "path": "/admin/project/edit/:id",
                  "routeName": "projectEdit",
                  "title": "编辑项目",
                  "icon": "Management",
                  "hidden": true,
                  "componentCode": "admin-project-edit",
                  "children": []
                },
                {
                  "menuCode": "admin-project-statistic",
                  "path": "/admin/project/statistic",
                  "routeName": "projectStatisticList",
                  "title": "项目打分统计",
                  "icon": "DataAnalysis",
                  "hidden": false,
                  "componentCode": "admin-project-statistic",
                  "children": [
                    {
                      "menuCode": "admin-project-statistic-detail",
                      "path": "/admin/project/statistic/:projectId",
                      "routeName": "projectStatisticDetail",
                      "title": "打分统计详情",
                      "icon": "DataAnalysis",
                      "hidden": true,
                      "componentCode": "admin-project-statistic-detail",
                      "children": []
                    }
                  ]
                }
              ]
        "name": "超级管理员"
            {
              "menuCode": "admin-reviewer-group",
              "path": "/admin/reviewer-group",
              "routeName": "reviewerGroupList",
              "title": "评分组管理",
              "icon": "UserFilled",
              "hidden": false,
              "componentCode": "admin-reviewer-group",
              "children": [
                {
                  "menuCode": "admin-reviewer-group-add",
                  "path": "/admin/reviewer-group/add",
                  "routeName": "reviewerGroupAdd",
                  "title": "评审队伍添加",
                  "icon": "OfficeBuilding",
                  "hidden": true,
                  "componentCode": "admin-reviewer-group-upsert",
                  "children": []
                },
                {
                  "menuCode": "admin-reviewer-group-edit",
                  "path": "/admin/reviewer-group/edit/:id",
                  "routeName": "reviewerGroupEdit",
                  "title": "评审队伍编辑",
                  "icon": "OfficeBuilding",
                  "hidden": true,
                  "componentCode": "admin-reviewer-group-upsert",
                  "children": []
                }
              ]
            },
            {
              "menuCode": "admin-scoring-stds",
              "path": "/admin/scoring-stds",
              "routeName": "scoringStdList",
              "title": "打分标准",
              "icon": "Checked",
              "hidden": false,
              "componentCode": "admin-scoring-stds",
              "children": []
            },
            {
              "menuCode": "admin-user",
              "path": "/admin/user",
              "routeName": "userList",
              "title": "用户管理",
              "icon": "User",
              "hidden": false,
              "componentCode": "admin-user",
              "children": []
            },
            {
              "menuCode": "admin-statistic",
              "path": "/admin/statistic",
              "routeName": "adminStatistic",
              "title": "统计面板",
              "icon": "Histogram",
              "hidden": false,
              "componentCode": "admin-statistic",
              "children": []
            },
            {
              "menuCode": "super-monitor",
              "path": "/admin/monitor",
              "routeName": "monitorRoot",
              "title": "系统监控",
              "icon": "Monitor",
              "hidden": false,
              "children": [
                {
                  "menuCode": "super-monitor-online",
                  "path": "/admin/monitor/online",
                  "routeName": "monitorOnline",
                  "title": "在线用户",
                  "icon": "UserFilled",
                  "hidden": false,
                  "componentCode": "super-monitor-online",
                  "children": []
                },
                {
                  "menuCode": "super-monitor-server",
                  "path": "/admin/monitor/server",
                  "routeName": "monitorServer",
                  "title": "服务监控",
                  "icon": "DataLine",
                  "hidden": false,
                  "componentCode": "super-monitor-server",
                  "children": []
                }
              ]
            }
      }
    }
  }
  ```

### 1.2 刷新 Token

- **接口地址**：`/auth/refresh`
- **请求方式**：POST
- **请求参数**：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | sid | string | 是 | 会话ID |
  | refreshToken | string | 是 | 刷新令牌 |
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "刷新成功",
    "data": {
      "token": "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9...",
      "refreshToken": "7f1b4e5c3a9b4df1b4d2e2a9c1d3f0ab",
      "sid": "7d2f7b72a6d7467e8b1d2e9b46b9e1a1",
      "expireTime": "2026-04-28 16:00:00"
    }
  }
  ```

### 1.3 退出登录

- **接口地址**：`/auth/logout`
- **请求方式**：POST
- **请求头**：`Authorization: Bearer {token}`
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "退出成功",
    "data": null
  }
  ```

### 1.4 查询我的在线会话

- **接口地址**：`/auth/sessions/me`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "查询成功",
    "data": [
      {
        "sid": "7d2f7b72a6d7467e8b1d2e9b46b9e1a1",
        "username": "admin",
        "role": "super_admin",
        "ip": "203.0.113.5",
        "device": "Windows/Chrome",
        "loginLocation": "CN/Guangdong/Shenzhen",
        "loginAt": "2026-04-28T08:00:00Z",
        "lastActiveAt": "2026-04-28T10:15:00Z",
        "status": "active"
      }
    ]
  }
  ```

### 1.4.1 获取当前用户动态路由树

- **接口地址**：`/auth/routes`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **说明**：用于前端动态路由注入。后端返回当前用户可访问的菜单/路由树，前端通过本地 `componentCode -> component` 白名单映射渲染页面。每个节点同时返回路由级 `roles` 和操作级 `permissionCodes`，前端不再根据 `path` 或 `menuCode` 推断权限范围。
- **响应示例**：

  ```json
  {
    "code": 200,
    "message": "查询成功",
    "data": [
        {
          "menuCode": "home",
          "path": "/home",
          "routeName": "home",
          "title": "首页",
          "icon": "HomeFilled",
          "hidden": false,
          "componentCode": "normal-home",
          "roles": ["super_admin", "admin", "scorer", "normal"],
          "permissionCodes": ["menu:home:view"],
          "children": []
        },
        {
          "menuCode": "admin",
          "path": "/admin",
          "routeName": "adminRoot",
          "title": "管理面板",
          "icon": "Setting",
          "hidden": false,
          "roles": ["super_admin", "admin"],
          "permissionCodes": ["menu:admin:view"],
          "children": [
            {
              "menuCode": "admin-project",
              "path": "/admin/project",
              "routeName": "projectList",
              "title": "项目管理",
              "icon": "Management",
              "hidden": false,
              "componentCode": "admin-project-list",
              "roles": ["super_admin", "admin"],
              "permissionCodes": ["menu:admin-project:view"]
            }
          ]
        }
      ]
    }
  ```

- **字段约束建议**：
  - `menuCode`、`routeName` 在同一树内应唯一。
  - `componentCode` 仅返回白名单值，不返回前端源码路径。
  - `roles` 表示该路由允许访问的全部角色集合，应由后端直接下发，不能由前端猜测。
  - `permissionCodes` 表示该路由对应的权限码集合，可用于后续更细粒度的守卫或按钮级控制。
  - `hidden=true` 仅影响菜单展示，不应绕过后端接口鉴权。

### 1.4.2 获取当前用户信息

- **接口地址**：`/auth/me`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **说明**：用于前端在刷新或首次进入时恢复当前用户身份信息、角色和权限摘要。
- **响应示例**：

  ```json
  {
    "code": 200,
    "message": "查询成功",
    "data": {
      "id": 1,
      "username": "admin",
      "name": "系统管理员",
      "role": "super_admin",
      "roles": ["super_admin"],
      "permissions": [
        "menu:home:view",
        "menu:scoring:view",
        "menu:scoring-list:view",
        "menu:scoring-project:view",
        "menu:scoring-groups:view",
        "menu:admin:view",
        "menu:admin-project:view",
        "menu:admin-project-edit:view",
        "menu:admin-project-statistic:view",
        "menu:admin-project-statistic-detail:view",
        "menu:admin-reviewer-group:view",
        "menu:admin-reviewer-group-add:view",
        "menu:admin-reviewer-group-edit:view",
        "menu:admin-scoring-stds:view",
        "menu:admin-user:view",
        "menu:admin-statistic:view",
        "menu:super-monitor:view",
        "menu:super-monitor-online:view",
        "menu:super-monitor-server:view"
      ]
    }
  }
  ```

### 1.4.3 菜单管理 CRUD

- **接口前缀**：`/admin/menus`
- **权限要求**：`ROLE_admin` 或 `ROLE_super_admin`

#### 1.4.3.1 查询菜单树

- **接口地址**：`/admin/menus`
- **请求方式**：GET
- **说明**：返回可管理的菜单树，包含 `roleCodes`、`hidden`、`isEnabled` 等字段。
- **缓存说明**：该接口当前仍直读数据库，不走 Redis 缓存；用于后台管理场景，数据量较小且需要实时反映最新配置。

#### 1.4.3.2 查询菜单详情

- **接口地址**：`/admin/menus/{id}`
- **请求方式**：GET

#### 1.4.3.3 创建菜单

- **接口地址**：`/admin/menus`
- **请求方式**：POST
- **请求体示例**：

  ```json
  {
    "parentId": 5,
    "menuCode": "admin-user",
    "menuType": "menu",
    "title": "用户管理",
    "path": "/admin/user",
    "routeName": "userList",
    "icon": "User",
    "hidden": false,
    "componentCode": "admin-user",
    "sortNum": 3,
    "isEnabled": true,
    "roleCodes": ["admin", "super_admin"]
  }
  ```
- **响应说明**：
  - 创建成功后，后端会返回本次保存对应的标准 SQL，便于前端展示和备份。
  - 推荐返回字段：
    - `data.sql`：单条核心 SQL
    - `data.fullSql`：完整事务 SQL
- **响应示例**：

  ```json
  {
    "code": 200,
    "message": "创建成功",
    "data": {
      "id": 23,
      "sql": "INSERT INTO sys_menu ...",
      "fullSql": "START TRANSACTION; ..."
    }
  }
  ```
- **缓存联动**：创建成功后会递增 `auth:menu:version`，使当前所有角色的 `/auth/routes` 缓存自然失效并在下次访问时自动回源重建。

#### 1.4.3.4 更新菜单

- **接口地址**：`/admin/menus/{id}`
- **请求方式**：PUT
- **说明**：`menuCode` 不允许修改，更新时需保持与原值一致；`roleCodes` 会覆盖重建。
- **响应说明**：
  - 更新成功后同样返回本次更新对应的标准 SQL。
  - 推荐返回字段：
    - `data.sql`
    - `data.fullSql`
- **缓存联动**：更新菜单名称、路径、图标、启用状态或角色绑定后，都会递增 `auth:menu:version`，刷新对应角色的路由树缓存。

#### 1.4.3.5 查询全部菜单 SQL

- **接口地址**：`/admin/menus/sql`
- **请求方式**：GET
- **说明**：用于菜单管理页展示当前全部菜单的 SQL 备份内容。
- **响应示例**：

  ```json
  {
    "code": 200,
    "message": "查询成功",
    "data": {
      "menuCount": 18,
      "generatedAt": "2026-05-29 16:30:00",
      "sql": "START TRANSACTION; ...",
      "fullSql": "START TRANSACTION; ..."
    }
  }
  ```

- **字段说明**：
  - `menuCount`：当前菜单数量
  - `generatedAt`：SQL 生成时间
  - `sql`：核心 SQL 文本
  - `fullSql`：完整事务 SQL 文本

#### 1.4.3.6 删除菜单

- **接口地址**：`/admin/menus/{id}`
- **请求方式**：DELETE
- **说明**：删除会级联软删除当前菜单及其子菜单，并清理相关角色绑定。
- **缓存联动**：删除完成后会递增 `auth:menu:version`，避免旧的 `/auth/routes` 结果继续返回已删除菜单。

### 1.5 管理员会话管理

#### 1.5.1 查询指定用户会话

- **接口地址**：`/admin/sessions`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**（Query）：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | userId | number | 是 | 用户ID |
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "查询成功",
    "data": [
      {
        "sid": "7d2f7b72a6d7467e8b1d2e9b46b9e1a1",
        "username": "admin",
        "role": "super_admin",
        "ip": "203.0.113.5",
        "device": "Windows/Chrome",
        "loginLocation": "CN/Guangdong/Shenzhen",
        "loginAt": "2026-04-28T08:00:00Z",
        "lastActiveAt": "2026-04-28T10:15:00Z",
        "status": "active"
      }
    ]
  }
  ```

#### 1.5.2 踢指定会话下线

- **接口地址**：`/admin/sessions/{sid}/kick`
- **请求方式**：POST
- **请求头**：`Authorization: Bearer {token}`
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "踢下线成功",
    "data": null
  }
  ```

#### 1.5.3 踢用户全部会话下线

- **接口地址**：`/admin/users/{userId}/kick-all`
- **请求方式**：POST
- **请求头**：`Authorization: Bearer {token}`
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "踢下线成功",
    "data": null
  }
  ```

#### 1.5.4 查询在线用户列表

- **接口地址**：`/admin/online-users`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**（Query）：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | page | number | 否 | 页码（默认1） |
  | size | number | 否 | 每页条数（默认10） |
  | role | string | 否 | 角色筛选；为空或不传则返回全部角色 |
  | keyWords | string | 否 | 关键词搜索 |
  | isEnabled | boolean | 否 | 按启用状态筛选；为空或不传则返回全部 |
  | onlineOnly | boolean | 否 | 在线口径开关；`true` 仅返回当前活跃在线用户，`false` 返回至少登录过一次的用户（不包含从未登录的用户） |

- 说明：
  - `onlineOnly=true` 时，列表仅展示最近活跃窗口内仍在线的用户。
  - `onlineOnly=false` 时，列表不再返回从未登录过的用户，以减少无效查询并避免误解为“全量用户列表”。
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "查询成功",
    "data": {
      "list": [
        {
          "id": 1,
          "username": "admin",
          "name": "超级管理员",
          "role": "super_admin",
          "isEnabled": true,
          "onlineCount": 2,
          "device": "Windows/Chrome",
          "loginLocation": "CN/Guangdong/Shenzhen",
          "lastActiveAt": "2026-04-29T08:12:00Z",
          "lastLoginAt": "2026-04-29T08:00:00Z"
        }
      ],
      "total": 1,
      "page": 1,
      "size": 10
    }
  }
  ```
- `onlineCount`是最近活跃的会话数

#### 1.5.4.1 在线用户概览统计

- **接口地址**：`/admin/online-users/overview`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **说明**：
  - 返回全量统计数据，**不受分页参数影响**，用于页面顶部的 StatCard 概览面板。
  - 与 `1.5.4 在线用户列表` 独立调用，概览数据反映系统全局状态。
  - 可选传入与列表相同的筛选参数（role / isEnabled / onlineOnly），概览数据按筛选条件聚合。
- **请求参数**（Query，均为可选）：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | role | string | 否 | 角色筛选；与列表筛选联动 |
  | isEnabled | boolean | 否 | 启用状态筛选；与列表筛选联动 |
  | onlineOnly | boolean | 否 | 在线口径开关；`true` 仅统计当前活跃在线用户，`false` 统计至少登录过一次的用户 |
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "查询成功",
    "data": {
      "totalUsers": 156,
      "onlineUserCount": 23,
      "activeSessionCount": 31,
      "disabledUserCount": 5
    }
  }
  ```
- **字段说明**：
  | 字段 | 类型 | 说明 |
  |------|------|------|
  | totalUsers | number | 系统用户总数（受筛选条件影响后的总量） |
  | onlineUserCount | number | 当前在线用户数（`onlineCount > 0` 的用户数，全量非分页） |
  | activeSessionCount | number | 活跃会话总量（所有在线用户 `onlineCount` 之和，全量非分页） |
  | disabledUserCount | number | 被禁用账号数（`isEnabled === false`，全量非分页） |

#### 1.5.5 服务监控（仅 super_admin）

- **说明**：
  - 该模块仅超级管理员可见。
  - 用于在后台查看数据库、Redis、JVM、主机资源和最近告警日志的轻量级状态。
  - 返回配置摘要时会自动脱敏，不返回密码明文。
  - 响应示例中的主机名/IP/端口为演示数据（数据库地址为本地隔离环境示例，如 `127.0.0.1:13306`），不代表真实环境；实际值以部署配置为准。

##### 1.5.5.1 查询监控总览

- **接口地址**：`/admin/monitor/dashboard`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **响应示例**：

  ```json
  {
    "code": 200,
    "message": "查询成功",
    "data": {
      "generatedAt": "2026-05-08 10:00:00",
      "overview": {
        "hostName": "gameeval-prod-01",
        "hostAddress": "192.0.2.10",
        "serverPort": 8080,
        "timeZone": "Asia/Shanghai",
        "appVersion": "1.4.2",
        "javaVersion": "17.0.10",
        "javaVendor": "Eclipse Adoptium",
        "startTime": "2026-05-08 09:20:00",
        "uptimeMillis": 2400000,
        "uptimeText": "0d 0h 40m 0s"
      },
      "health": {
        "overallStatus": "UP",
        "datasourceStatus": "UP",
        "redisStatus": "UP",
        "message": "数据库和 Redis 均正常"
      },
      "datasource": {
        "status": "UP",
        "message": "连接正常",
        "jdbcType": "mariadb",
        "jdbcUrlMasked": "jdbc:mariadb://127.0.0.1:13306/gameeval_test",
        "driverClassName": "org.mariadb.jdbc.Driver",
        "usernameMasked": "r***t",
        "activeConnections": 1,
        "idleConnections": 4,
        "totalConnections": 5,
        "maximumPoolSize": 20,
        "minimumIdle": 5,
        "threadsAwaitingConnection": 0
      },
      "redis": {
        "status": "UP",
        "message": "连接正常",
        "host": "localhost",
        "port": 6379,
        "database": 0,
        "timeoutMillis": 5000,
        "poolMaxActive": 8,
        "poolMaxIdle": 8,
        "poolMinIdle": 0,
        "poolMaxWaitMillis": -1,
        "ping": "PONG"
      },
      "jvm": {
        "heapUsedBytes": 12345678,
        "heapCommittedBytes": 268435456,
        "heapMaxBytes": 536870912,
        "nonHeapUsedBytes": 23456789,
        "nonHeapCommittedBytes": 251658240,
        "threadCount": 64,
        "daemonThreadCount": 12,
        "peakThreadCount": 72,
        "gcCount": 18,
        "gcTimeMillis": 420
      },
      "os": {
        "systemCpuLoadPercent": 12.34,
        "processCpuLoadPercent": 4.56,
        "osName": "Linux",
        "osVersion": "6.8.0-31-generic",
        "osArch": "amd64",
        "availableProcessors": 8,
        "totalPhysicalMemoryBytes": 17179869184,
        "freePhysicalMemoryBytes": 8589934592,
        "usedPhysicalMemoryBytes": 8589934592,
        "memoryUsagePercent": 50.0,
        "diskTotalBytes": 1099511627776,
        "diskFreeBytes": 549755813888,
        "diskUsedBytes": 549755813888,
        "diskUsagePercent": 50.0
      },
      "config": {
        "datasourceUrlMasked": "jdbc:mariadb://127.0.0.1:13306/gameeval_test",
        "datasourceHost": "127.0.0.1",
        "datasourcePort": 13306,
        "datasourceDatabase": "gameeval_test",
        "datasourceDriverClassName": "org.mariadb.jdbc.Driver",
        "datasourceUsernameMasked": "r***t",
        "redisHost": "localhost",
        "redisPort": 6379,
        "redisDatabase": 0,
        "redisTimeoutMillis": 5000,
        "redisPoolMaxActive": 8,
        "redisPoolMaxIdle": 8,
        "redisPoolMinIdle": 0,
        "redisPoolMaxWaitMillis": -1,
        "serverPort": 8080,
        "timeZone": "Asia/Shanghai",
        "cacheSchedulerEnabled": true
      },
      "logs": [
        {
          "time": "2026-05-08 09:58:00",
          "level": "WARN",
          "content": "数据库连接池活跃连接数短暂升高"
        },
        {
          "time": "2026-05-08 09:59:00",
          "level": "ERROR",
          "content": "Redis 连接异常: Connection timed out"
        }
      ]
    }
  }
  ```

- **字段说明**：
  | 字段名 | 类型 | 说明 |
  |--------|------|------|
  | overview.appVersion | string | 应用版本号，支持通过 `APP_VERSION` 在部署时覆盖 |
  | overview.hostAddress | string | 主机 IP 地址或容器内地址 |
  | os.osName | string | 操作系统名称 |
  | os.osVersion | string | 操作系统版本 |
  | os.osArch | string | 操作系统架构 |
  | os.availableProcessors | number | CPU 总核心数 |
  | logs | array | 最近的告警/错误日志，默认返回 5 条 |
  | logs[].time | string | 日志时间 |
  | logs[].level | string | 日志级别，通常为 `WARN` 或 `ERROR` |
  | logs[].content | string | 日志内容摘要 |

##### 1.5.5.2 查询单项监控

- **接口地址**：
  - `/admin/monitor/overview`
  - `/admin/monitor/health`
  - `/admin/monitor/datasource`
  - `/admin/monitor/redis`
  - `/admin/monitor/jvm`
  - `/admin/monitor/os`
  - `/admin/monitor/config`
  - `/admin/monitor/logs`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **说明**：单项接口返回与总览相同的数据片段，前端可按需调用。

##### 1.5.5.3 前端面板对接说明

- **适用场景**：后台服务监控页面。
- **访问权限**：仅 `super_admin`。
- **认证方式说明**：
  - 普通监控接口仍使用 `Authorization: Bearer {token}`。
  - `GET /admin/monitor/stream` 属于 SSE 长连接，浏览器原生 `EventSource` 不能自定义请求头，因此前端需要将 token 放到查询参数中。
  - 当前约定的参数名为 `accessToken`，示例：`/api/v1/admin/monitor/stream?accessToken=xxx`。
  - 后端过滤器仅对 `/admin/monitor/stream` 放行该查询参数认证，不会对其它接口开放这个入口。
- **推荐接入方式**：
  1. 页面进入时优先请求 `/admin/monitor/dashboard`，一次性拿到总览、健康、数据库、Redis、JVM、主机、配置摘要和最近日志。
  2. 如果页面需要局部刷新，再按卡片区域拆分调用 `/admin/monitor/overview`、`/admin/monitor/health`、`/admin/monitor/datasource`、`/admin/monitor/redis`、`/admin/monitor/jvm`、`/admin/monitor/os`、`/admin/monitor/config`、`/admin/monitor/logs`。
  3. 刷新周期建议为 10 秒到 30 秒，不建议高频轮询。
- **页面展示建议**：
  - 顶部总览卡：应用状态、启动时间、运行时长、实例端口。
  - 中部资源卡：数据库、Redis、JVM、主机资源。
  - 底部配置卡：只读展示关键配置摘要。
  - 底部日志卡：展示最近 5 条 `WARN/ERROR` 记录，不展示完整堆栈。
- **前端处理规则**：
  - 仅展示，不可编辑。
  - 所有敏感字段保持脱敏展示，不得回显密码原文。
  - 当 `health.overallStatus != UP` 时，页面应高亮告警态。
  - 当某个分项接口返回 `DOWN` 时，卡片应单独显示失败状态，不影响其他卡片渲染。
  - 首屏加载先走普通 `GET /admin/monitor/dashboard`，首屏完成后再建立 SSE 连接做实时刷新。
  - 建立 SSE 时必须携带最新 token；如果用户刷新了登录态，前端应主动重建连接，避免使用旧 token 导致 `401`。
  - SSE 断开时，前端应自动降级为轮询 `/admin/monitor/health`、`/admin/monitor/jvm`、`/admin/monitor/os`。
  - 日志卡建议低频刷新，优先和 `config` 同步刷新即可。
- **数据结构建议**：
  - `dashboard` 作为首屏聚合数据源。
  - `overview`、`health`、`datasource`、`redis`、`jvm`、`os`、`config`、`logs` 作为可复用子数据源。
  - 页面组件建议按“总览卡 / 状态卡 / 资源卡 / 配置卡”拆分。

##### 1.5.5.5 SSE 实时刷新建议

- **推荐用途**：
  - `health`：整体健康态
  - `jvm`：堆内存、线程数、GC
  - `os`：CPU、内存、磁盘
  - `logs`：最近告警与错误摘要
- **认证注意事项**：
  - SSE 连接请使用 `EventSource` 连接 `/admin/monitor/stream?accessToken={token}`。
  - 不要尝试在前端给 `EventSource` 设置 `Authorization` 请求头，这在浏览器里不可用。
  - SSE 连接失败若返回 `401`，优先检查 token 是否过期或是否未拼接到 URL。
- **不建议频繁推送的内容**：
  - `config`：配置摘要变化很少，首屏加载后低频刷新即可
  - `datasource`、`redis`：一般只需低频刷新或页面进入时刷新
  - `logs`：只保留最近 5 条，刷新频率与 `config` 保持一致即可
- **前端处理建议**：
  1. 页面进入时先请求 `dashboard`。
  2. `dashboard` 渲染完成后再连接 SSE。
  3. SSE 消息到达后，只更新对应卡片，不要整页重渲染。
  4. 关闭页面或路由切换时记得关闭连接。
  5. 断线重连失败后切换回轮询。

- **消息格式建议**：

  ```text
  event: health
  data: {"overallStatus":"UP","datasourceStatus":"UP","redisStatus":"UP","message":"数据库和 Redis 均正常"}

  event: jvm
  data: {"heapUsedBytes":12345678,"heapCommittedBytes":268435456,"heapMaxBytes":536870912,"threadCount":64}

  event: os
  data: {"systemCpuLoadPercent":12.34,"processCpuLoadPercent":4.56,"memoryUsagePercent":50.0,"diskUsagePercent":50.0}

  event: logs
  data: [{"time":"2026-05-08 09:58:00","level":"WARN","content":"数据库连接池活跃连接数短暂升高"}]
  ```

- **前端状态建议**：
  - `dashboardData`：首屏聚合数据
  - `realtimeData`：SSE 增量数据
  - `connectionStatus`：`connecting` / `open` / `closed` / `fallback`
  - `retryCount`：重连次数
  - `lastUpdateAt`：最近更新时间

##### 1.5.5.4 前端请求示例

- **聚合请求**：
  ```http
  GET /admin/monitor/dashboard
  Authorization: Bearer {token}
  ```
- **局部刷新请求**：
  ```http
  GET /admin/monitor/health
  Authorization: Bearer {token}
  ```
  ```http
  GET /admin/monitor/jvm
  Authorization: Bearer {token}
  ```

## 2. 用户管理模块（超级管理员/管理员）

### 2.1 创建用户并分配评审组(可批量创建)

- **接口地址**：`/users`
- **请求方式**：POST
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | users | array | 是 | 用户列表 |
  | users[].username | string | 是 | 用户名（唯一） |
  | users[].password | string | 是 | 密码 |
  | users[].name | string | 是 | 真实姓名 |
  | users[].role | string | 是 | 角色（super_admin/admin/scorer/normal） |
  | users[].isEnabled | boolean | 否 | 是否启用（默认true） |
  | users[].reviewerGroupIds | array | 否 | 评审组ID（自动加入该评审组） |
- **请求示例**：
  ```json
  {
    "users": [
      {
        "username": "newuser01",
        "name": "新用户01",
        "role": "scorer",
        "isEnabled": true,
        "password": "<user-password>",
        "reviewerGroupIds": [1, 2, 6]
      }
    ]
  }
  ```
- **响应示例**：

```json
{
  "code": 200,
  "message": "创建成功",
  "data": [
    {
      "id": 15,
      "username": "newuser01",
      "name": "新用户01",
      "role": "scorer",
      "isEnabled": true,
      "createTime": "2026-03-03 18:30:00",
      "reviewerGroupIds": [1, 2, 6],
      "reviewerGroupName": "中期答辩评审组"
    }
  ]
}
```

### 2.2 编辑用户

- **接口地址**：`/users/{userId}`
- **请求方式**：PUT
- **请求头**：`Authorization: Bearer {token}`
- **路径参数**：`userId` - 用户ID
- **请求参数**：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | name | string | 否 | 真实姓名 |
  | role | string | 否 | 角色 |
  | isEnabled | boolean | 否 | 是否启用 |
  | newPassword | string | 否 | 新密码 |
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "编辑成功",
    "data": null
  }
  ```

### 2.3 删除用户

- **接口地址**：`/users/{userId}`
- **请求方式**：DELETE
- **请求头**：`Authorization: Bearer {token}`
- **路径参数**：`userId` - 用户ID
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "删除成功",
    "data": null
  }
  ```

### 2.4 获取用户列表

- **接口地址**：`/users`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**（Query）：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | page | number | 否 | 页码（默认1） |
  | size | number | 否 | 每页条数（默认10） |
  | role | string | 否 | 角色筛选 |
  | keyWords | string | 否 | 关键词搜索 |
  | isEnabled | Boolean | 否 | 按启用状态筛选；不传时仅返回启用用户，`true` 返回启用用户，`false` 返回禁用用户 |
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "查询成功",
    "data": {
      "list": [
        {
          "id": 1,
          "username": "admin",
          "name": "超级管理员",
          "role": "super_admin",
          "isEnabled": true,
          "createTime": "2026-01-27 09:00:00",
          "reviewerGroupIds": [1, 2]
        }
      ],
      "total": 1,
      "page": 1,
      "size": 10
    }
  }
  ```

### 2.5 批量启用/禁用用户

- **接口地址**：`/users/batch-status`
- **请求方式**：PUT
- **请求头**：`Authorization: Bearer {token}`
- **权限要求**：仅超级管理员、管理员可调用
- **请求参数**：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | userIds | array | 是 | 需要批量操作的用户ID列表 |
  | isEnabled | boolean | 是 | 目标状态，`true` 为启用，`false` 为禁用 |
- **请求示例**：
  ```json
  {
    "userIds": [2, 3, 4],
    "isEnabled": false
  }
  ```
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "批量禁用完成",
    "data": {
      "totalCount": 3,
      "successCount": 2,
      "failCount": 1,
      "failedIds": [4]
    }
  }
  ```
- **说明**
  - 允许部分成功，不会因为单个用户失败导致整批回滚
  - `failedIds` 表示本次未成功修改状态的用户ID列表，前端可直接用于提示或高亮
- **典型错误**
  - 400：`userIds` 为空、参数类型错误
  - 403：当前用户无权限操作
  - 404：用户不存在或批量接口暂未实现
  - 500：服务器内部错误

### 2.6 批量删除用户

- **接口地址**：`/users/batch-delete`
- **请求方式**：DELETE
- **请求头**：`Authorization: Bearer {token}`
- **权限要求**：仅超级管理员、管理员可调用
- **请求参数**：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | userIds | array | 是 | 需要批量删除的用户ID列表 |
- **请求示例**：
  ```json
  {
    "userIds": [2, 3, 4]
  }
  ```
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "批量删除完成",
    "data": {
      "totalCount": 3,
      "successCount": 2,
      "failCount": 1,
      "failedIds": [4]
    }
  }
  ```
- **说明**
  - 允许部分成功，不会因为单个用户失败导致整批回滚
  - `failedIds` 表示本次未成功删除的用户ID列表
- **典型错误**
  - 400：`userIds` 为空、参数类型错误
  - 403：当前用户无权限操作
  - 404：用户不存在或批量接口暂未实现
  - 409：禁止删除当前登录用户、禁止删除超级管理员
  - 500：服务器内部错误

### 2.7 批量获取用户详情 (需求性调整，不完全符合restFul)

- **接口地址**：`/users/batch-query`
- **请求方式**：POST
- **请求头**：`Authorization: Bearer {token}`
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | ids | array | 是 | 用户ID列表 |
  | includeDisabled | boolean | 否 | 是否包含被禁用用户（默认false） |
- **响应示例**：

```json
{
  "code": 200,
  "message": "查询成功",
  "data": [
    {
      "id": 2,
      "username": "scorer01",
      "name": "cxk001",
      "role": "scorer",
      "isEnabled": true,
      "createTime": "2026-02-24 10:00:00"
    },
    {
      "id": 3,
      "username": "scorer02",
      "name": "cxk002",
      "role": "scorer",
      "isEnabled": true,
      "createTime": "2026-02-24 10:05:00"
    }
  ]
}
```

### 2.8 用户更改自己的密码

- **接口地址**：`/users/me/password`
- **请求方式**：PUT
- **请求头**：`Authorization: Bearer {token}`
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | oldPassword | String | 是 | 用户正在使用的密码 |
  | newPassword | String | 是 | 用户想要更改成的密码 |
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "编辑成功",
    "data": null
  }
  ```

### 2.9 获取用户概览统计

- **接口地址**：`/users/overview`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **权限要求**：仅超级管理员、管理员可调用
- **请求参数**：无
- **响应示例**：

```json
{
  "code": 200,
  "message": "查询成功",
  "data": {
    "totalUsers": 120,
    "adminUsers": 6,
    "scorerUsers": 88,
    "normalUsers": 26
  }
}
```

- **字段说明**：
  | 字段名 | 类型 | 说明 |
  |--------|------|------|
  | totalUsers | number | 用户总数 |
  | adminUsers | number | 管理员与超级管理员总数 |
  | scorerUsers | number | 打分用户总数 |
  | normalUsers | number | 普通用户总数 |

## 3. 打分标准管理模块（管理员）

### 3.1 创建打分标准

- **接口地址**：`/scoring-standards`
- **请求方式**：POST
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | name | string | 是 | 打分标准名 |
  | categories | array | 是 | 分类列表，至少 1 个分类 |
  | categories[].name | string | 是 | 分类名称 |
  | categories[].description | string | 否 | 分类描述 |
  | categories[].indicators | array | 是 | 分类下指标列表，至少 1 个指标 |
  | categories[].indicators[].name | string | 是 | 指标名称 |
  | categories[].indicators[].description | string | 否 | 指标说明 |
  | categories[].indicators[].minScore | number | 是 | 分值最小值 |
  | categories[].indicators[].maxScore | number | 是 | 分值最大值 |
- **兼容说明**：
  - 创建接口仍兼容旧字段 `indicators`，但前端应优先使用 `categories`。
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "创建成功",
    "data": {
      "id": 1,
      "name": "项目1的打分标准",
      "categories": [
        {
          "id": 11,
          "name": "项目质量",
          "description": "项目整体质量评价",
          "indicators": [
            {
              "id": 1,
              "name": "复杂程度",
              "description": "课题的技术复杂程度",
              "minScore": 1,
              "maxScore": 5
            }
          ]
        }
      ],
      "indicators": [
        {
          "id": 1,
          "name": "复杂程度",
          "description": "课题的技术复杂程度",
          "categoryId": 11,
          "minScore": 1,
          "maxScore": 5
        }
      ],
      "createTime": "2026-01-27 10:30:00"
    }
  }
  ```

### 3.2 获取打分标准列表

- **接口地址**：`/scoring-standards`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | keyWords | string | 否 | 模糊搜索关键词 |
  | page | number | 否 | 页码（默认1） |
  | size | number | 否 | 每页条数（默认10） |
- **响应示例**：

  ```json
  {
    "code": 200,
    "message": "查询成功",
    "data": {
      "list": [
        {
          "id": 1,
          "name": "项目1的打分标准",
          "categories": [
            {
              "id": 11,
              "name": "项目质量",
              "description": "项目整体质量评价",
              "indicators": [
                {
                  "id": 1,
                  "name": "复杂程度",
                  "description": "课题的技术复杂程度",
                  "minScore": 1,
                  "maxScore": 5
                }
              ]
            }
          ],
          "indicators": [
            {
              "id": 1,
              "name": "复杂程度",
              "description": "课题的技术复杂程度",
              "categoryId": 11,
              "minScore": 1,
              "maxScore": 5
            }
          ],
          "createTime": "2026-01-27 10:30:00"
        },
        {
          "id": 2,
          "name": "项目2的打分标准",
          "categories": [
            {
              "id": 21,
              "name": "展示表现",
              "description": "展示和答辩表现",
              "indicators": [
                {
                  "id": 3,
                  "name": "复杂程度",
                  "description": "课题的技术复杂程度",
                  "minScore": 1,
                  "maxScore": 5
                }
              ]
            }
          ],
          "indicators": [
            {
              "id": 3,
              "name": "复杂程度",
              "description": "课题的技术复杂程度",
              "categoryId": 21,
              "minScore": 1,
              "maxScore": 5
            }
          ],
          "createTime": "2026-01-27 10:30:00"
        }
      ],
      "total": 23,
      "page": 1,
      "size": 10
    }
  }
  ```

### 3.3 获取单个打分标准详情

- **接口地址**：`/scoring-standards/{standardId}`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **路径参数**：`standardId` - 标准ID
- **响应说明**：
  - 返回 `categories`（新结构）与 `indicators`（兼容结构）。
  - 前端渲染应优先读取 `categories`，`indicators` 作为兼容回退字段。
- **响应示例**：同上（单个标准详情）

### 3.4 编辑打分标准

- **接口地址**：`/scoring-standards/{standardId}`
- **请求方式**：PUT
- **请求头**：`Authorization: Bearer {token}`
- **路径参数**：`standardId` - 标准ID
- **请求参数**：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | name | string | 否 | 打分标准名 |
  | categories | array | 否 | 分类列表，建议作为主结构传递 |
  | categories[].id | number | 否 | 分类ID；有值表示更新，无值表示新增 |
  | categories[].name | string | 是 | 分类名称 |
  | categories[].description | string | 否 | 分类描述 |
  | categories[].indicators | array | 是 | 分类下指标列表 |
  | categories[].indicators[].id | number | 否 | 指标ID；有值表示更新，无值表示新增 |
  | categories[].indicators[].name | string | 是 | 指标名称 |
  | categories[].indicators[].description | string | 否 | 指标说明 |
  | categories[].indicators[].minScore | number | 是 | 分值最小值 |
  | categories[].indicators[].maxScore | number | 是 | 分值最大值 |
- **更新策略说明**：
  - 请求中有且带 `id` 的分类/指标：更新。
  - 请求中有但不带 `id` 的分类/指标：新增。
  - 库中存在但请求缺失的分类/指标：删除。
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "编辑成功",
    "data": null
  }
  ```

### 3.5 获取打分标准概览统计

- **接口地址**：`/scoring-standards/overview`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **权限要求**：仅超级管理员、管理员可调用
- **请求参数**：无
- **响应示例**：

```json
{
  "code": 200,
  "message": "查询成功",
  "data": {
    "totalStandards": 23,
    "enabledStandards": 20
  }
}
```

- **字段说明**：
  | 字段名 | 类型 | 说明 |
  |--------|------|------|
  | totalStandards | number | 打分标准总数 |
  | enabledStandards | number | 已启用打分标准总数 |

## 4. 项目管理模块（管理员）

### 4.1 创建项目

- **接口地址**：`/projects`
- **请求方式**：POST
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | name | string | 是 | 项目名称 |
  | description | string | 否 | 项目描述 |
  | startDate | string | 是 | 起始日期（yyyy-MM-dd HH:mm） |
  | endDate | string | 是 | 结束日期（yyyy-MM-dd HH:mm） |
  | isEnabled | boolean | 否 | 是否启用（默认true） |
  | standardId | number | 是 | 关联打分标准ID |
  | maliciousRuleType | string | 否 | 恶意判定规则：`AUTO`/`THRESHOLD`，默认 `AUTO` |
  | maliciousScoreLower | number | 否 | 恶意总分阈值下限（仅 `THRESHOLD` 生效） |
  | maliciousScoreUpper | number | 否 | 恶意总分阈值上限（仅 `THRESHOLD` 生效） |
  | groupIds | array | 是 | 关联小组ID列表 |
  | reviewerGroupId | number | 是 | 评审组ID，后端将自动绑定该评审组成员为打分用户 |
- **参数规则**：
  - 创建项目时不再接收 `scorerIds`，打分用户统一由 `reviewerGroupId` 推导。
  - 当 `maliciousRuleType=THRESHOLD` 时，`maliciousScoreLower` 与 `maliciousScoreUpper` 必须同时传入，且 `lower <= upper`。
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "创建成功",
    "data": {
      "id": 1,
      "name": "2026中期答辩",
      "description": "2026年度中期答辩打分",
      "startDate": "2026-03-01 08:10",
      "endDate": "2026-03-15 10:59",
      "status": "not_started",
      "isEnabled": true,
      "standardId": 1,
      "maliciousRuleType": "AUTO",
      "maliciousScoreLower": null,
      "maliciousScoreUpper": null,
      "groupIds": [1, 2],
      "scorerIds": [2, 3],
      "reviewerGroupId": 9,
      "creatorId": 1,
      "createTime": "2026-01-27 11:00:00"
    }
  }
  ```

### 4.2 编辑项目

- **接口地址**：`/projects/{projectId}`
- **请求方式**：PUT
- **请求头**：`Authorization: Bearer {token}`
- **路径参数**：`projectId` - 项目ID
- **请求参数**：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | name | string | 否 | 项目名称 |
  | description | string | 否 | 项目描述 |
  | startDate | string | 否 | 起始日期（yyyy-MM-dd HH:mm） |
  | endDate | string | 否 | 结束日期（yyyy-MM-dd HH:mm） |
  | isEnabled | boolean | 否 | 是否启用 |
  | standardId | number | 否 | 关联打分标准ID |
  | maliciousRuleType | string | 否 | 恶意判定规则：`AUTO`/`THRESHOLD` |
  | maliciousScoreLower | number | 否 | 恶意总分阈值下限（仅 `THRESHOLD` 生效） |
  | maliciousScoreUpper | number | 否 | 恶意总分阈值上限（仅 `THRESHOLD` 生效） |
  | groupIds | array | 否 | 关联小组ID列表 |
  | scorerIds | array | 否 | 手动调整可参与打分的用户ID列表 |
- **参数规则**：
  - 当 `maliciousRuleType=THRESHOLD` 时，`maliciousScoreLower` 与 `maliciousScoreUpper` 必须同时有效，且 `lower <= upper`。
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "编辑成功",
    "data": null
  }
  ```

### 4.3 结束项目

- **接口地址**：`/projects/{projectId}/end`
- **请求方式**：POST
- **请求头**：`Authorization: Bearer {token}`
- **路径参数**：`projectId` - 项目ID
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "项目已结束",
    "data": null
  }
  ```

### 4.4 获取项目列表

- **接口地址**：`/projects`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**（Query）：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | page | number | 否 | 页码（默认1） |
  | size | number | 否 | 每页条数（默认10） |
  | status | string | 否 | 项目状态（not_started/ongoing/ended） |
  | isEnabled | boolean | 否 | 是否启用 |
  | keyWords | string | 否 | 模糊查询关键字 |
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "查询成功",
    "data": {
      "list": [
        {
          "id": 1,
          "name": "2026中期答辩",
          "status": "not_started",
          "isEnabled": true,
          "maliciousRuleType": "AUTO",
          "maliciousScoreLower": null,
          "maliciousScoreUpper": null,
          "startDate": "2026-03-01 08:10",
          "endDate": "2026-03-15 10:59"
        }
      ],
      "total": 1,
      "page": 1,
      "size": 10,
      "keyWords": ""
    }
  }
  ```

### 4.5 获取单个项目详情

- **接口地址**：`/projects/{projectId}`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **路径参数**：`projectId` - 项目ID
- **响应示例**：同创建项目响应（完整详情）

### 4.6 获取当前用户授权的项目列表

- **接口地址**：`/projects/authorized`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**（Query）：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | page | number | 否 | 页码（默认1） |
  | size | number | 否 | 每页条数（默认10） |
  | status | string | 否 | 项目状态（not_started/ongoing/ended） |
  | isEnabled | boolean | 否 | 是否启用 |
  | keyWords | string | 否 | 模糊查询关键字 |
- **响应示例**：同上（列表格式）

### 4.7 获取项目概览统计

- **接口地址**：`/projects/overview`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **权限要求**：仅超级管理员、管理员可调用
- **请求参数**：无
- **响应示例**：

```json
{
  "code": 200,
  "message": "查询成功",
  "data": {
    "totalProjects": 42,
    "notStartedProjects": 10,
    "ongoingProjects": 25,
    "endedProjects": 7
  }
}
```

- **字段说明**：
  | 字段名 | 类型 | 说明 |
  |--------|------|------|
  | totalProjects | number | 项目总数 |
  | notStartedProjects | number | 未开始项目数（status=not_started） |
  | ongoingProjects | number | 进行中项目数（status=ongoing） |
  | endedProjects | number | 已截止项目数（status=ended） |

## 5. 小组管理模块（管理员）

### 5.1 创建小组

- **接口地址**：`/groups`
- **请求方式**：POST
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**：
  | 参数名 | 类型 | 必需 | 说明 |
  |------|------|------|------|
  | name | String | 是 | 小组名称，不能为空 |
  | description | String | 否 | 小组描述 |
  | isEnabled | Integer | 否 | 是否启用，默认为 1（启用）。0=禁用，1=启用 |
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "创建成功",
    "data": {
      "id": 1,
      "name": "小组名称",
      "description": "小组描述",
      "isEnabled": 1,
      "createTime": "2026-03-20 10:30:00",
      "updateTime": "2026-03-20 10:30:00"
    }
  }
  ```
- **注意**
- 只有管理员（super_admin、admin）可以创建小组
- 创建小组时不关联任何项目
- 返回的响应中不包含 projectId 和 relationId

### 5.1.1 批量创建小组

- **接口地址**：`/groups/batch-create`
- **请求方式**：POST
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**：
  | 参数名 | 类型 | 必需 | 说明 |
  |------|------|------|------|
  | prefixName | String | 是 |小组名称前缀 |
  | name | String | 是 | 小组名称，不能为空 |
  | startIndex | String | 是 | 小组数字开始下标 |
  | endIndex | String | 否 | 小组数字结束下标 |
  | description | String | 否 | 小组描述 |
  | isEnabled | Integer | 否 | 是否启用，默认为 1（启用）。0=禁用，1=启用 |
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "创建成功",
    "data": {
      "list": [
        {
          "id": 1,
          "name": "计算机学院小组1",
          "description": "小组描述",
          "isEnabled": 1,
          "createTime": "2026-03-20 10:30:00",
          "updateTime": "2026-03-20 10:30:00"
        },
        {
          "id": 2,
          "name": "计算机学院小组2",
          "description": "小组描述",
          "isEnabled": 1,
          "createTime": "2026-03-20 10:30:00",
          "updateTime": "2026-03-20 10:30:00"
        }
      ]
    }
  }
  ```
- **注意**
- 只有管理员（super_admin、admin）可以创建小组
- 创建小组时不关联任何项目
- 返回的响应中不包含 projectId 和 relationId

### 5.2 将小组关联到项目

- **接口地址**：`/groups/{groupId}/add-to-project`
- **请求方式**：POST
- **请求头**：`Authorization: Bearer {token}`
  **请求参数**
  | 字段 | 类型 | 必需 | 说明 |
  |------|------|------|------|
  | groupId | Long | 是 | 小组 ID |
  | projectId | Long | 是 | 项目 ID |

**响应示例（成功）**

```json
{
  "code": 200,
  "message": "关联成功",
  "data": {
    "id": 1,
    "name": "小组名称",
    "description": "小组描述",
    "projectId": 100,
    "relationId": 50,
    "isEnabled": 1,
    "createTime": "2026-03-20 10:30:00",
    "updateTime": "2026-03-20 10:30:00"
  }
}
```

**可能的错误响应**

```json
{
  "code": 400,
  "message": "小组已经关联到该项目"
}
```

**业务规则**

- 只有管理员可以关联小组到项目
- 小组必须存在
- 项目必须存在且未结束
- 同一小组和项目的组合只能关联一次
- 关联后会清除相关缓存

### 5.3 编辑小组

- **接口地址**：`/groups/{groupId}`
- **请求方式**：PUT
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**：
  | 字段 | 类型 | 必需 | 说明 |
  |------|------|------|------|
  | name | String | 是 | 小组名称，不能为空 |
  | description | String | 否 | 小组描述 |
  | isEnabled | Integer | 否 | 是否启用。0=禁用，1=启用 |

**响应示例（成功）**

```json
{
  "code": 200,
  "message": "编辑成功",
  "data": {
    "id": 1,
    "name": "更新后的小组名称",
    "description": "更新后的小组描述",
    "isEnabled": 1,
    "createTime": "2026-03-20 10:30:00",
    "updateTime": "2026-03-20 10:35:00"
  }
}
```

**业务规则**

- 只有管理员可以编辑小组
- 小组必须存在
- 编辑后会清除该小组关联的所有项目的缓存
- 编辑后会清除相关打分人员的授权项目缓存

---

### 5.4 获取项目受评分的小组列表

- **接口地址**：`/projects/{projectId}/groups`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **路径参数**：`projectId` - 项目ID
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "查询成功",
    "data": [
      {
        "id": 42,
        "name": "小组1",
        "description": "项目2的小组",
        "projectId": 27,
        "relationId": 203,
        "isEnabled": 1,
        "createTime": "2026-03-20 20:39:40",
        "updateTime": "2026-03-20 20:39:40"
      }
    ]
  }
  ```

### 5.5 查询所有被打分组（小组）

- **接口地址**：`/groups`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **路径参数**：`projectId` - 项目ID
- **请求参数**（Query）：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | page | number | 否 | 页码（默认1） |
  | size | number | 否 | 每页条数（默认10） |
  | keyWords | string | 否 | 关键词搜索 |
- **响应示例**：

```json
{
  "code": 200,
  "message": "查询成功",
  "data": {
    "list": [
      {
        "id": 1,
        "name": "第一小组",
        "projectId": 1,
        "projectName": "2026中期答辩",
        "createTime": "2026-02-01 10:00:00",
        "updateTime": "2026-02-01 10:00:00"
      },
      {
        "id": 2,
        "name": "第二小组",
        "projectId": 1,
        "projectName": "2026中期答辩",
        "createTime": "2026-02-01 10:05:00",
        "updateTime": "2026-02-01 10:05:00"
      }
    ],
    "total": 2,
    "page": 1,
    "size": 10
  }
}
```

### 5.6 获取小组概览统计

- **接口地址**：`/groups/overview`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **权限要求**：仅超级管理员、管理员可调用
- **请求参数**：无
- **响应示例**：

```json
{
  "code": 200,
  "message": "查询成功",
  "data": {
    "totalGroups": 66,
    "activeGroups": 61,
    "totalMembers": 314,
    "avgGroupSize": 4.76
  }
}
```

- **字段说明**：
  | 字段名 | 类型 | 说明 |
  |--------|------|------|
  | totalGroups | number | 小组总数 |
  | activeGroups | number | 启用小组总数 |
  | totalMembers | number | 小组成员总数 |
  | avgGroupSize | number | 平均小组规模（保留2位小数） |

## 6. 打分模块（打分用户）

### 6.0 文件上传与提交链路说明

- **适用场景**：学生在作业提交页上传项目文件或 PPT，前端先完成文件上传，再通过提交接口把文件元数据写入后端。
- **链路说明**：
  1. 前端先判断当前用户是否可提交，调用 `GET /submissions/my/projects` 获取可提交项目列表。
  2. 前端将文件上传到 BFF/文件服务，得到 `filePath`、`fileHash`、`fileSize`、`fileOriginalName` 等元数据。
  3. 前端调用 `POST /submissions` 创建或覆盖提交记录。
  4. 如果文件服务采用异步确认模式，再调用 `POST /submissions/callback` 回传上传结果。
  5. 教师或管理员在提交详情接口中查看文件下载链接并执行下载。
- **文件类型说明**：
  - 实际允许的文件类型由项目配置决定，通常从项目的 `submissionFileTypes`、`submissionPptTypes` 读取。
  - 后端只保存文件元数据与路径，不直接承载大文件上传。
- **安全说明**：
  - 文件路径、哈希和文件名应由文件服务生成并校验，前端不得伪造。
  - 上传完成后，后端应基于项目、用户和文件元数据做合法性校验。

### 6.1 提交/修改打分

- **接口地址**：`/scoring/records`
- **请求方式**：POST
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | projectId | number | 是 | 项目ID |
  | groupId | number | 是 | 被打分组ID |
  | scores | array | 是 | 各指标打分 |
  | scores[].indicatorId | number | 是 | 指标ID |
  | scores[].score | number | 是 | 打分值 |
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "打分成功",
    "data": {
      "id": 1,
      "projectId": 1,
      "groupId": 1,
      "userId": 2,
      "isMalicious": 0,
      "scores": [
        {
          "indicatorId": 1,
          "score": 4
        },
        {
          "indicatorId": 2,
          "score": 2
        }
      ],
      "totalScore": 6,
      "createTime": "2026-01-27 14:00:00",
      "updateTime": "2026-01-27 14:00:00"
    }
  }
  ```

### 6.2 获取用户对指定小组的打分记录

- **接口地址**：`/scoring/records`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**（Query）：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | projectId | number | 是 | 项目ID |
  | groupId | number | 是 | 小组ID |
- **响应示例**：同上（单个打分记录）

### 6.3 获取用户对项目内所有小组的打分记录

- **接口地址**：`/projects/{projectId}/records`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**（Query）：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | page | number | 否 | 页码（默认1） |
  | size | number | 否 | 每页条数（默认10） |
  | isMalicious | number | 否 | 恶意标记筛选：`0`=非恶意，`1`=恶意；不传表示全部 |
- **响应示例**：

  ```json
  {
    "code": 200,
    "message": "获取成功",
    "data": {
      "list": [
        {
          "id": 1,
          "projectId": 1,
          "groupId": 1,
          "userId": 2,
          "isMalicious": 0,
          "scores": [
            {
              "indicatorId": 1,
              "score": 4
            },
            {
              "indicatorId": 2,
              "score": 2
            }
          ],
          "totalScore": 6,
          "createTime": "2026-01-27 14:00:00",
          "updateTime": "2026-01-27 14:00:00"
        },
        {
          "id": 2,
          "projectId": 1,
          "groupId": 1,
          "userId": 2,
          "isMalicious": 1,
          "scores": [
            {
              "indicatorId": 1,
              "score": 4
            },
            {
              "indicatorId": 2,
              "score": 2
            }
          ],
          "totalScore": 6,
          "createTime": "2026-01-27 14:00:00",
          "updateTime": "2026-01-27 14:00:00"
        }
      ],
      "total": 21,
      "page": 1,
      "size": 10
    }
  }
  ```

### 6.4 获取用户打分概览数据统计

- **接口地址**：`/scoring/overview`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**：无
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "获取成功",
    "data": {
      "totalProjects": 10,
      "ongoingProjects": 5,
      "completedProjects": 3,
      "pendingProjects": 2
    }
  }
  ```
- **字段说明**：
  | 字段名 | 类型 | 说明 |
  |--------|------|------|
  | totalProjects | number | 用户有权打分的项目总数 |
  | ongoingProjects | number | 状态为"进行中"的项目数 |
  | completedProjects | number | 用户已完成打分的项目数（所有小组都评分过） |
  | pendingProjects | number | 用户待完成打分的项目数（存在未评的小组） |
- **业务逻辑说明**：
  - 基于用户被授权的项目列表
  - `ongoingProjects` = 状态为ongoing的项目数
  - `completedProjects` = 用户对所有小组都完成打分的项目数
  - `pendingProjects` = 用户对至少有一个小组未打分的项目数

### 6.5 学生提交文件管理

#### 6.5.1 获取当前用户可提交项目列表

- **接口地址**：`/submissions/my/projects`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **说明**：用于前端提交页初始化，返回当前用户可提交作业的项目列表。
- **响应示例**：

  ```json
  {
    "code": 200,
    "message": "查询成功",
    "data": [
      {
        "projectId": 1,
        "projectName": "2026中期答辩",
        "allowSubmission": true,
        "startDate": "2026-03-01 08:10",
        "endDate": "2026-03-15 10:59",
        "status": "ongoing"
      }
    ]
  }
  ```

#### 6.5.2 创建或覆盖提交

- **接口地址**：`/submissions`
- **请求方式**：POST
- **请求头**：`Authorization: Bearer {token}`
- **说明**：用于学生提交文件元数据。文件本体应已由 BFF/文件服务完成上传，后端只接收文件路径和文件摘要信息。
- **请求参数**：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | projectId | number | 是 | 项目ID |
  | filePath | string | 是 | 文件存储路径 |
  | fileHash | string | 是 | 文件哈希 |
  | fileSize | number | 是 | 文件大小（字节） |
  | fileOriginalName | string | 是 | 原始文件名 |
  | pptPath | string | 否 | PPT 文件路径 |
  | pptHash | string | 否 | PPT 文件哈希 |
  | pptSize | number | 否 | PPT 文件大小（字节） |
  | pptOriginalName | string | 否 | PPT 原始文件名 |
- **响应示例**：

  ```json
  {
    "code": 200,
    "message": "提交成功",
    "data": {
      "id": 101,
      "projectId": 1,
      "projectName": "2026中期答辩",
      "userId": 12,
      "filePath": "/upload/submissions/2026/03/abc.zip",
      "fileHash": "c1f5d8...",
      "fileSize": 5242880,
      "fileOriginalName": "project-demo.zip",
      "pptPath": "/upload/submissions/2026/03/demo.pptx",
      "pptHash": "9ac2b1...",
      "pptSize": 3145728,
      "pptOriginalName": "答辩展示.pptx",
      "status": "submitted",
      "createTime": "2026-03-03 18:30:00",
      "updateTime": "2026-03-03 18:30:00"
    }
  }
  ```
- **业务规则**：
  - 同一用户在同一项目下重复提交时，应视为覆盖更新。
  - 项目未开放提交、项目已结束、用户无提交资格时应返回失败。
  - 文件扩展名、大小、哈希应与文件服务侧结果一致。

#### 6.5.3 上传结果回调

- **接口地址**：`/submissions/callback`
- **请求方式**：POST
- **请求头**：`Authorization: Bearer {token}`
- **说明**：用于文件服务在上传完成后回调后端，补全提交记录中的文件信息。
- **请求参数**：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | projectId | number | 是 | 项目ID |
  | filePath | string | 是 | 文件存储路径 |
  | fileHash | string | 是 | 文件哈希 |
  | fileSize | number | 是 | 文件大小（字节） |
  | fileOriginalName | string | 是 | 原始文件名 |
  | fileType | string | 否 | 文件类型标识，例如 `file` / `ppt` |
- **响应示例**：

  ```json
  {
    "code": 200,
    "message": "回调成功",
    "data": {
      "id": 101,
      "projectId": 1,
      "userId": 12,
      "filePath": "/upload/submissions/2026/03/abc.zip",
      "fileHash": "c1f5d8...",
      "fileSize": 5242880,
      "fileOriginalName": "project-demo.zip",
      "status": "submitted"
    }
  }
  ```
- **说明**：
  - 当前控制器会自动使用登录用户作为回调归属用户。
  - 回调接口主要用于文件服务和后端状态同步，不建议前端直接手动调用。

#### 6.5.4 查询我的提交记录

- **接口地址**：`/submissions/my?projectId={id}`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **说明**：获取当前用户对某个项目的最新提交记录。

#### 6.5.5 查询我的历史提交

- **接口地址**：`/submissions/my/history`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**（Query）：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | page | number | 否 | 页码（默认1） |
  | size | number | 否 | 每页条数（默认10） |
  | projectId | number | 否 | 项目筛选 |
  | status | string | 否 | 提交状态筛选 |
- **说明**：用于“提交历史”页面展示当前用户所有提交记录。

#### 6.5.6 查询我的提交评分结果

- **接口地址**：`/submissions/my/score?submissionId={id}`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **说明**：仅返回当前用户提交的最终评分结果，隐藏 AI 原始推理和未确认过程。

#### 6.5.7 教师/管理员查看提交详情

- **接口地址**：`/submissions/{id}`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **说明**：返回提交详情与文件下载链接，供评分工作台或管理页使用。

#### 6.5.8 提交评分工作台列表

- **接口地址**：`/submissions/grading-list`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**（Query）：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | projectId | number | 否 | 项目ID |
  | status | string | 否 | 提交状态 |
  | page | number | 否 | 页码 |
- **说明**：用于教师端查看待评分与已评分的提交列表。

#### 6.5.9 提交评分结果

- **接口地址**：`/submissions/{id}/score`
- **请求方式**：POST
- **请求头**：`Authorization: Bearer {token}`
- **请求体示例**：

  ```json
  {
    "dimensionScores": [
      {
        "dimensionId": 1,
        "score": 20
      }
    ],
    "totalScore": 95,
    "comment": "整体完成度较高"
  }
  ```

#### 6.5.10 导出提交与评分结果

- **接口地址**：`/submissions/export`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**（Query）：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | projectId | number | 否 | 项目ID |
  | status | string | 否 | 提交状态 |
- **响应**：文件流（CSV/Excel）

#### 6.5.11 前端上传建议

- **推荐实现**：前端上传文件后优先拿到文件服务返回的元数据，再调用 `/submissions` 保存业务记录。
- **上传校验**：
  - 先校验文件类型和大小，再发起上传。
  - 上传成功后要保留 `filePath` 和 `fileHash`，避免页面刷新后丢失。
  - 若提交页同时支持文件和 PPT，两个附件应分别保存元数据，避免互相覆盖。
- **展示建议**：
  - 列表页展示文件名、大小、提交时间、提交状态。
  - 详情页展示下载链接、评分状态、最终得分与评语。
  - 若上传失败，应区分“文件上传失败”和“业务提交失败”，方便用户重试。

## 7. 统计与导出模块

### 7.1 获取项目打分统计

- **接口地址**：`/projects/{projectId}/statistics`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **路径参数**：`projectId` - 项目ID
- **说明**：该接口现已支持**评委标准化 + 异常检测 + 原始/处理后双展示**。其中 `averageScore` 为兼容旧前端保留字段，语义等同于 `processedAverageScore`。
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "查询成功",
    "data": {
      "groupAverage": [
        {
          "groupId": 1,
          "groupName": "第一小组",
          "averageScore": 4.63,
          "rawAverageScore": 4.41,
          "normalizedAverageScore": 4.58,
          "processedAverageScore": 4.63,
          "abnormalCount": 1,
          "sampleSize": 6,
          "validSampleSize": 5
        }
      ],
      "indicatorAverage": [
        {
          "indicatorId": 1,
          "indicatorName": "复杂程度",
          "averageScore": 4.27,
          "rawAverageScore": 4.08,
          "normalizedAverageScore": 4.21,
          "processedAverageScore": 4.27,
          "abnormalCount": 1,
          "totalAbnormalCount": 2,
          "sampleSize": 6,
          "validSampleSize": 5
        }
      ],
      "scorerDistribution": [
        {
          "userId": 2,
          "userName": "打分员01",
          "scoreRange": "4-6分",
          "count": 3
        }
      ]
    }
  }
  ```
- **字段说明**：
  | 字段名 | 类型 | 说明 |
  |--------|------|------|
  | groupAverage | array | 小组维度统计结果，按处理后均分倒序返回 |
  | groupAverage[].groupId | number | 小组ID |
  | groupAverage[].groupName | string | 小组名称 |
  | groupAverage[].averageScore | number | 兼容字段，等于 `processedAverageScore` |
  | groupAverage[].rawAverageScore | number | 原始平均分，未做标准化和异常剔除 |
  | groupAverage[].normalizedAverageScore | number | 标准化后平均分，已消除评委整体偏严/偏松影响，但未剔除异常值 |
  | groupAverage[].processedAverageScore | number | 处理后平均分，基于标准化结果剔除恶意评分后计算 |
  | groupAverage[].abnormalCount | number | 判定为恶意评分的条数（按项目规则） |
  | groupAverage[].sampleSize | number | 原始样本总数 |
  | groupAverage[].validSampleSize | number | 剔除异常值后的有效样本数 |
  | indicatorAverage | array | 指标维度统计结果，按处理后均分倒序返回 |
  | indicatorAverage[].indicatorId | number | 指标ID |
  | indicatorAverage[].indicatorName | string | 指标名称 |
  | indicatorAverage[].averageScore | number | 兼容字段，等于 `processedAverageScore` |
  | indicatorAverage[].rawAverageScore | number | 原始平均分，未做标准化和异常剔除 |
  | indicatorAverage[].normalizedAverageScore | number | 标准化后平均分，已消除评委整体偏严/偏松影响，但未剔除异常值 |
  | indicatorAverage[].processedAverageScore | number | 处理后平均分，基于标准化结果剔除恶意评分后计算 |
  | indicatorAverage[].abnormalCount | number | 该指标自身的恶意评分数（按该指标评分分布检测） |
  | indicatorAverage[].totalAbnormalCount | number | 总恶意评分数（沿用原项目规则口径，用于兼容旧统计语义） |
  | indicatorAverage[].sampleSize | number | 原始样本总数 |
  | indicatorAverage[].validSampleSize | number | 按指标维度剔除异常值后的有效样本数 |
  | scorerDistribution | array | 打分用户分布统计 |
  | scorerDistribution[].userId | number | 打分用户ID |
  | scorerDistribution[].userName | string | 打分用户名称 |
  | scorerDistribution[].scoreRange | string | 该打分用户在该项目下的实际总分区间，格式为 `最小分-最大分`；若最小值和最大值相同，则显示单个分值 |
  | scorerDistribution[].count | number | 该用户落在当前分值区间的记录数 |
- **统计逻辑说明**：
  - **原始平均分**：直接基于原始打分求平均。
  - **标准化平均分**：按评委在当前统计范围内的整体均值做中心化处理，公式为 `adjusted = raw - scorerMean + overallMean`。
  - **指标异常计数口径**：`indicatorAverage[].abnormalCount` 按单个指标维度检测；`indicatorAverage[].totalAbnormalCount` 保留项目级恶意判定总量口径。
  - **恶意判定规则**（项目级）：
    - `AUTO`：使用 MAD 低分单侧规则 `x < median - 3 × 1.4826 × MAD` 标记恶意评分。
    - `THRESHOLD`：使用项目配置阈值区间，`x < lower` 或 `x > upper` 标记恶意评分。
  - **处理后平均分**：先按项目规则标记恶意评分，再在**非恶意样本**上计算标准化后的平均值。
  - **降级策略**：`AUTO` 模式在样本量过少时会跳过异常检测，仅保留标准化结果。

### 7.1.1 获取项目内指定小组的指标平均得分明细

- **接口地址**：`/projects/{projectId}/statistics/groups/{groupId}`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **路径参数**：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | projectId | number | 是 | 项目ID |
  | groupId | number | 是 | 小组ID |
- **响应示例**：
  ```json
  {
    "code": 200,
    "message": "查询成功",
    "data": {
      "groupId": 1,
      "groupName": "第一小组",
      "indicatorAverage": [
        {
          "indicatorId": 1,
          "indicatorName": "复杂程度",
          "averageScore": 4.35
        },
        {
          "indicatorId": 2,
          "indicatorName": "创新性",
          "averageScore": 3.92
        }
      ]
    }
  }
  ```
- **字段说明**：
  | 字段名 | 类型 | 说明 |
  |--------|------|------|
  | groupId | number | 小组ID |
  | groupName | string | 小组名称 |
  | indicatorAverage | array | 当前小组各指标平均得分 |
  | indicatorAverage[].indicatorId | number | 指标ID |
  | indicatorAverage[].indicatorName | string | 指标名称 |
  | indicatorAverage[].averageScore | number | 指标平均得分 |

### 7.2 获取平台全局统计数据

- **接口地址**：`/statistics/platform`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **权限要求**：仅超级管理员、管理员可调用
- **请求参数**：无
- **响应示例**：

  ```json
  {
    "code": 200,
    "message": "查询成功",
    "data": {
      "dates": ["2026-03-17", "2026-03-18", "..."],
      "projectTrend": [500, 800, 750, "..."],
      "scoreTrend": [12, 8, 15, "..."],
      "averageScoreTrend": [4.56, 4.61, 4.58, "..."]
    }
  }
  ```

- **字段说明**：
  | 字段名 | 类型 | 说明 |
  |--------|------|------|
  | totalProjects | number | 累计项目总数 |
  | totalScores | number | 本周新增评分数 |
  | averageScore | number | 平台平均得分（具体满分由各项目的打分标准决定） |
  <!-- | projectTrend | array | 过去30天项目数量趋势 |
  | scoreTrend | array | 过去30天平均得分趋势 |
  | rateTrend | array | 过去30天项目通过率趋势 | -->

- **说明**：
  - `averageScore` 的含义为平台所有已评分项目的平均得分
  - 平均得分的满分值由各项目关联的打分标准决定，不同项目可能有不同的满分
  - 建议后端在计算时对不同满分的项目进行归一化处理或在响应中返回标准满分信息

### 7.3 导出项目打分数据

- **接口地址**：`/projects/{projectId}/export`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **路径参数**：`projectId` - 项目ID
- **请求参数**（Query）：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | projectId | string | 是 | 项目唯一标识 ID |
  | format | string | 否 | 导出格式（excel/csv，默认excel） |
- **响应**：文件流（直接下载）
- **说明**：
  - 导出文件包含项目的所有打分记录、小组统计、指标统计等数据
  - 文件名格式：`项目名_打分统计_{时间戳}.xlsx`

### 7.4 导出当前项目小组的打分数据

- **接口地址**：`/projects/{projectId}/export/group-indicator-items`
- **请求方式**：GET
- **请求参数**（Query）：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | projectId | string | 是 | 项目唯一标识 ID |
  | format | string | 否 | 导出格式（excel/csv，默认excel） |

- **响应头**：  
  `Content-Type` 根据请求格式返回对应 MIME 类型：
  - `excel` → `application/vnd.openxmlformats-officedocument.spreadsheetml.sheet`
  - `csv` → `text/csv; charset=utf-8`
- **响应体**：文件二进制流，客户端需作为文件下载。
- **说明**：
  - 导出文件包含项目的所有打分记录、小组统计、指标统计等数据
  - 文件名格式：`项目名_打分统计_{时间戳}.xlsx`

- **导出数据列说明**

| 列名         | 说明                                         |
| ------------ | -------------------------------------------- |
| 项目名称     | 当前项目名称                                 |
| 评分标准     | 当前项目使用的评分标准名称                   |
| 小组名称     | 小组名称                                     |
| 评分项       | 评分项名称                                   |
| 每项得分明细 | 该小组在该评分项下的所有得分，用英文逗号分隔 |
| 平均分       | 该小组在该评分项下的得分平均值               |
| 评分次数     | 该小组在该评分项下被评分的总次数             |

- **错误响应**

| HTTP 状态码 | 错误码                  | 说明                         |
| ----------- | ----------------------- | ---------------------------- |
| `400`       | `INVALID_FORMAT`        | `format` 参数值不合法        |
| `404`       | `PROJECT_NOT_FOUND`     | 指定项目不存在               |
| `500`       | `INTERNAL_SERVER_ERROR` | 服务器内部错误，生成文件失败 |

- **请求示例**
  导出为 Excel 文件

```http
GET /projects/114514/export/group-indicator-items?format=excel
```

### 7.5 导出项目异常打分记录（方案 B）

- **接口地址**：`/projects/{projectId}/export/abnormal-scores`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **路径参数**：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | projectId | number | 是 | 项目ID |
- **请求参数**：无
- **响应**：Excel 文件流（直接下载）
- **说明**：
  - 仅导出被判定为异常的打分记录。
  - 判定规则与统计接口保持一致，按项目策略执行：
    - `AUTO`：`x < median - 3 × 1.4826 × MAD`
    - `THRESHOLD`：`x < lower` 或 `x > upper`
  - 当项目不存在异常记录时，返回错误提示：`当前项目暂无被标记为异常的打分记录`。
  - 文件名格式：`项目名_异常打分记录_{时间戳}.xlsx`。

- **导出数据列说明**

| 列名         | 说明                                               |
| ------------ | -------------------------------------------------- |
| 项目名称     | 当前项目名称                                       |
| 记录ID       | 打分记录ID（`scoring_record.id`）                  |
| 小组ID       | 被评分小组ID                                       |
| 小组名称     | 被评分小组名称                                     |
| 评委ID       | 打分用户ID                                         |
| 评委姓名     | 打分用户姓名                                       |
| 原始总分     | 打分记录原始总分（未标准化）                       |
| 标准化后分数 | 按评委偏严/偏松校正后的分数                        |
| 偏差绝对值   | `AUTO` 模式取原始总分与中位数之差的绝对值，`THRESHOLD` 模式显示 `-` |
| 异常阈值     | `AUTO` 模式为 MAD 距离阈值；`THRESHOLD` 模式为 `-` |
| 打分时间     | 打分记录创建时间                                   |
| 异常规则     | 具体触发规则文本（AUTO 或 THRESHOLD）              |

- **请求示例**

```http
GET /projects/114514/export/abnormal-scores
```

## 8. 评审组管理模块（管理员）

### 8.1 创建评审组

- **接口地址**：`/reviewer-groups`
- **请求方式**：POST
- **请求头**：`Authorization: Bearer {token}`
- **请求参数**：
  | 参数名 | 类型 | 必填 | 说明 |
  |--------|------|------|------|
  | name | string | 是 | 评审组名称 |
  | description | string | 否 | 评审组描述 |
  | isEnabled | boolean | 否 | 是否启用，默认true |
  | memberIds | array | 是 | 评审组成员ID列表 |
- **响应**：

```json
{
  "code": 200,
  "message": "创建成功",
  "data": {
    "id": 1,
    "name": "中期答辩评审组",
    "description": "负责2026年中期答辩评审",
    "creatorId": 1,
    "isEnabled": true,
    "memberIds": [2, 3, 4, 5],
    "createTime": "2026-02-24 21:30:00",
    "updateTime": "2026-02-24 21:30:00"
  }
}
```

### 8.2 获取评审组列表

- **接口地址**：`/reviewer-groups`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- - **请求参数**：
    | 参数名 | 类型 | 必填 | 说明 |
    |--------|------|------|------|
    | keyWords | string | 否 | 关键词搜索 |
- **响应示例**：

```json
{
  "code": 200,
  "message": "查询成功",
  "data": [
    {
      "id": 1,
      "name": "中期答辩评审组",
      "description": "负责2026年中期答辩评审",
      "creatorId": 1,
      "isEnabled": true,
      "memberIds": [2, 3, 4, 5],
      "createTime": "2026-02-24 21:30:00",
      "updateTime": "2026-02-24 21:30:00"
    },
    {
      "id": 2,
      "name": "期末答辩评审组",
      "description": "负责2026年期末答辩评审",
      "creatorId": 1,
      "isEnabled": true,
      "memberIds": [3, 6, 7],
      "createTime": "2026-02-24 21:35:00",
      "updateTime": "2026-02-24 21:35:00"
    }
  ]
}
```

### 8.3 获取评审组详情

- **接口地址**：`/reviewer-groups/{groupId}`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **路径参数**：`groupId` - 评审组ID
- **响应示例**：

```json
{
  "code": 200,
  "message": "查询成功",
  "data": {
    "id": 1,
    "name": "中期答辩评审组",
    "description": "负责2026年中期答辩评审",
    "creatorId": 1,
    "isEnabled": true,
    "memberIds": [2, 3, 4, 5],
    "createTime": "2026-02-24 21:30:00",
    "updateTime": "2026-02-24 21:30:00"
  }
}
```

### 8.4 编辑评审组

- **接口地址**：`/reviewer-groups/{groupId}`
- **请求方式**：PUT
- **请求头**：`Authorization: Bearer {token}`
- **路径参数**：`groupId` - 评审组ID
- - **请求参数**：
    | 参数名 | 类型 | 必填 | 说明 |
    |--------|------|------|------|
    | name | string | 是 | 评审组名称 |
    | description | string | 否 | 评审组描述 |
    | isEnabled | boolean | 否 | 是否启用，默认true |
    | memberIds | array | 是 | 评审组成员ID列表 |
- **响应示例**：

```json
{
  "code": 200,
  "message": "编辑成功",
  "data": {
    "id": 1,
    "name": "2026中期答辩评审组",
    "description": "负责2026年中期答辩评审",
    "creatorId": 1,
    "isEnabled": true,
    "memberIds": [2, 3, 4, 5, 6],
    "createTime": "2026-02-24 21:30:00",
    "updateTime": "2026-03-03 19:45:00"
  }
}
```

### 8.5 获取评审组概览统计

- **接口地址**：`/reviewer-groups/overview`
- **请求方式**：GET
- **请求头**：`Authorization: Bearer {token}`
- **权限要求**：仅超级管理员、管理员可调用
- **请求参数**：无
- **响应示例**：

```json
{
  "code": 200,
  "message": "查询成功",
  "data": {
    "totalGroups": 18,
    "activeGroups": 16,
    "totalMembers": 92,
    "avgGroupSize": 5.11
  }
}
```

- **字段说明**：
  | 字段名 | 类型 | 说明 |
  |--------|------|------|
  | totalGroups | number | 评审组总数 |
  | activeGroups | number | 启用评审组总数 |
  | totalMembers | number | 评审组成员总数 |
  | avgGroupSize | number | 平均评审组规模（保留2位小数） |

---

## 📊 统计与分析体系完整指南

### 系统架构（方案 C：全局 & 项目统计两层模式）

该系统提供两层统计能力，为管理员提供完整的数据分析体验：

```
┌─────────────────────────────────────────────────────────┐
│  管理员仪表板                                           │
├─────────────────────────────────────────────────────────┤
│                                                         │
│  ┌───────────────────────────────────────────────────┐ │
│  │ 层级 1：平台全局统计 (/admin/statistic)           │ │
│  │ - 调用 API：GET /statistics/platform               │ │
│  │ - 展示：整体趋势、关键指标、洞察建议              │ │
│  │ - 用户：超级管理员/管理员（全局概览）            │ │
│  ├───────────────────────────────────────────────────┤ │
│  │ ✓ 核心指标卡片：总项目数、新增评分、平均得分    │ │
│  │ ✓ 30天趋势图表：项目数趋势、评分趋势、通过率    │ │
│  │ ✓ 关键洞察 & 优化建议                            │ │
│  └───────────────────────────────────────────────────┘ │
│                           ↓                             │
│  ┌───────────────────────────────────────────────────┐ │
│  │ 层级 2：项目级统计 (/admin/project/statistic)     │ │
│  │ - 路由1：项目列表页（选择项目）                  │ │
│  │ - 路由2：项目详情页（查看统计）                  │ │
│  │ - 调用 API：GET /projects/{projectId}/statistics │ │
│  │ - 展示：小组成绩、指标分析、评分分布             │ │
│  │ - 支持数据导出：GET /projects/{projectId}/export │ │
│  │ - 异常记录导出：GET /projects/{projectId}/export/abnormal-scores │ │
│  ├───────────────────────────────────────────────────┤ │
│  │ ✓ 小组统计：各小组平均得分、评分进度            │ │
│  │ ✓ 指标分析：各评分指标的平均得分                │ │
│  │ ✓ 评分分布：评分人的打分情况统计                │ │
│  │ ✓ 数据导出：支持 Excel/CSV 格式导出            │ │
│  └───────────────────────────────────────────────────┘ │
│                                                         │
└─────────────────────────────────────────────────────────┘
```

### API 调用流程示例

**场景 1：浏览平台统计大盘**

```bash
GET /api/v1/statistics/platform
✓ 获取平台全局汇总数据
✓ 用于展示整体态势和趋势分析
```

**场景 2：查看特定项目统计**

```bash
1. GET /api/v1/projects                           # 列表选择项目
2. GET /api/v1/projects/{projectId}/statistics    # 获取该项目统计
3. GET /api/v1/projects/{projectId}/statistics/groups/{groupId}  # 可选：查看小组指标平均分明细
4. GET /api/v1/projects/{projectId}/export        # 可选：导出数据
5. GET /api/v1/projects/{projectId}/export/abnormal-scores  # 可选：导出异常打分记录
```

### 前端页面路由对应关系

| 页面功能     | 路由路径                              | 调用 API                                                | 说明                   |
| ------------ | ------------------------------------- | ------------------------------------------------------- | ---------------------- |
| 平台统计大盘 | `/admin/statistic`                    | `GET /statistics/platform`                              | 全局汇总数据概览       |
| 项目统计列表 | `/admin/project/statistic`            | `GET /projects`                                         | 项目选择界面           |
| 项目统计详情 | `/admin/project/statistic/:projectId` | `GET /projects/{projectId}/statistics`                  | 单项目详细统计         |
| 小组得分明细 | （在详情页内弹窗）                    | `GET /projects/{projectId}/statistics/groups/{groupId}` | 查看单小组按指标平均分 |
| 数据导出     | （在详情页内）                        | `GET /projects/{projectId}/export`                      | 导出项目统计数据       |
| 异常导出     | （在详情页内）                        | `GET /projects/{projectId}/export/abnormal-scores`      | 导出异常打分记录       |

### 实现建议

**后端需要实现的 API：**

1. ✅ **平台全局统计** - `GET /statistics/platform`
   - 汇总所有项目数据
   - 计算平台级别的平均分、驳回率等
   - 返回30天趋势数据

2. ✅ **项目统计** - `GET /projects/{projectId}/statistics`（已有）
   - 返回小组平均分、指标平均分、评分分布等

3. ✅ **小组指标明细统计** - `GET /projects/{projectId}/statistics/groups/{groupId}`
   - 返回指定小组的指标平均分明细
   - 用于详情页“查看明细”弹窗

4. ✅ **导出功能** - `GET /projects/{projectId}/export`（需完善）
   - 支持 Excel/CSV 格式
   - 返回文件流供客户端下载

5. ✅ **异常打分导出（方案 B）** - `GET /projects/{projectId}/export/abnormal-scores`

- 导出 MAD 规则标记的异常记录
- 返回 Excel 文件流供客户端下载

---

## 总结

1. **权限控制**：接口权限严格区分超级管理员、管理员、打分用户、普通用户，核心操作需验证token和角色权限。
2. **核心流程**：管理员创建项目→配置打分标准→关联小组和打分用户→打分用户完成打分→管理员查看统计/导出数据。
3. **状态控制**：项目结束后禁止新增/修改打分记录，保证数据的最终性；通过`isEnabled`开关控制项目是否可用。
4. **统计体系**：采用两层模式提供完整的数据分析能力
   - **层级 1 平台全局统计**：汇总所有项目的评分数据，展示平台级别的关键指标和趋势
   - **层级 2 项目级统计**：单个项目的详细统计，包括小组成绩、指标分析、评分分布等
   - **特别说明**：平均得分的满分值由各项目的打分标准决定，不同项目可能有不同的满分，后端应支持灵活的标准化处理
