# API 测试步骤（使用 curl 或 Postman）

## GET /users 查询参数字段说明

用于分页查询用户列表，支持按角色、关键词和启用状态筛选。

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `page` | Integer | 否 | 页码，默认 `1` |
| `size` | Integer | 否 | 每页条数，默认 `10` |
| `role` | String | 否 | 按角色筛选 |
| `keyWords` | String | 否 | 按用户名或姓名模糊搜索 |
| `isEnabled` | Boolean | 否 | 按启用状态筛选；不传时仅返回启用用户，`true` 返回启用用户，`false` 返回禁用用户 |

### 示例请求

```bash
GET http://localhost:8080/users?page=1&size=10
Authorization: Bearer {token}
```

```bash
GET http://localhost:8080/users?page=1&size=10&isEnabled=true
Authorization: Bearer {token}
```

```bash
GET http://localhost:8080/users?page=1&size=10&isEnabled=false
Authorization: Bearer {token}
```

---

## 1️⃣ 创建小组（仅基本信息）
```bash
POST http://localhost:8080/groups
Authorization: Bearer {token}
Content-Type: application/json

{
  "name": "测试小组A",
  "description": "测试小组描述",
  "isEnabled": 1
}
```

**预期响应**: 返回 groupId (假如为 100)

---

## 2️⃣ 将小组添加到项目
```bash
POST http://localhost:8080/groups/100/add-to-project
Authorization: Bearer {token}
Content-Type: application/json

{
  "projectId": 16
}
```

**预期行为**: 
- ✅ 应该看到日志：`【项目小组缓存】设置成功: key=project:groups:16, ttl=1800s`
- ✅ 新小组立即对 getProjectGroups 可见

**关键日志信息查看**:
```
// 设置成功
【Redis设置成功】key=project:groups:16, expireSeconds=1800

// Redis 中确实存储了数据
【Redis获取成功】key=project:groups:16, value类型=ArrayList
```

---

## 3️⃣ 编辑小组信息
```bash
PUT http://localhost:8080/groups/100
Authorization: Bearer {token}
Content-Type: application/json

{
  "name": "测试小组A_更新后",
  "description": "更新的描述",
  "isEnabled": 1
}
```

**预期行为**:
- ✅ 更新小组 info 表
- ✅ 清除所有包含此小组的 project:groups:{projectId} 缓存
- ✅ 重新加载并缓存

---

## 4️⃣ 查询项目的小组列表
```bash
GET http://localhost:8080/projects/16/groups
Authorization: Bearer {token}
```

**预期行为**:
- 首次调用：`【Redis获取】key=project:groups:16 不存在` → 查询数据库 → 设置缓存
- 第二次调用：`【Redis获取成功】key=project:groups:16, value类型=ArrayList` → 缓存命中

---

## ✅ 成功标志

看到以下日志，表示一切正常工作：

```
【项目小组缓存】设置成功: key=project:groups:16, ttl=1800s
【Redis设置成功】key=project:groups:16, expireSeconds=1800
【Redis获取成功】key=project:groups:16, value类型=ArrayList
```

如果缓存失败，会看到：
```
【项目小组缓存】设置失败: key=project:groups:16
【Redis设置失败】异常: {错误信息}
```

---

## 🔍 排查步骤

如果缓存不工作：

1. **检查 Redis 是否运行**:
   ```bash
   redis-cli ping
   # 应返回 PONG
   ```

2. **查看实际 Redis 中的 key**:
   ```bash
   redis-cli GET project:groups:16
   # 应该返回序列化的 JSON 数据
   ```

3. **检查日志中是否有异常**:
   - 搜索 `【Redis设置失败】`
   - 搜索 `异常` 关键字

