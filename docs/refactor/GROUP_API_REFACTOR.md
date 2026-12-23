# 小组管理 API 重构说明文档

## 重构背景

原有的创建小组 API 将"创建小组"和"关联项目"的逻辑耦合在一个接口中。为了提高 API 的灵活性和可复用性，现在将该功能拆分为三个独立的 API，并新增了编辑小组功能。

## 核心变化

### 1. API 接口变更

| 功能 | 原 API | 新 API | 变化说明 |
|------|--------|--------|---------|
| 创建小组 | `POST /groups` | `POST /groups` | 不再需要 projectId，改为接收 name、description、isEnabled |
| 关联小组到项目 | 无（在创建时完成） | `POST /groups/{groupId}/add-to-project` | 新增，专门用于关联 |
| 编辑小组 | 无 | `PUT /groups/{groupId}` | 新增，用于编辑小组基本信息 |
| 查询小组列表 | `GET /groups` | `GET /groups` | 保持不变 |
| 获取项目的小组列表 | 无 | 无 | 保持不变（在 ProjectController 中） |

---

## 详细接口定义

### 1. 创建小组

**请求**
```http
POST /groups
Content-Type: application/json
Authorization: Bearer {token}

{
  "name": "小组名称",
  "description": "小组描述",
  "isEnabled": 1
}
```

**请求参数说明**
| 字段 | 类型 | 必需 | 说明 |
|------|------|------|------|
| name | String | 是 | 小组名称，不能为空 |
| description | String | 否 | 小组描述 |
| isEnabled | Integer | 否 | 是否启用，默认为 1（启用）。0=禁用，1=启用 |

**响应示例（成功）**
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

**注意**
- 只有管理员（super_admin、admin）可以创建小组
- 创建小组时不关联任何项目
- 返回的响应中不包含 projectId 和 relationId

---

### 2. 将小组关联到项目

**请求**
```http
POST /groups/{groupId}/add-to-project
Content-Type: application/json
Authorization: Bearer {token}

{
  "groupId": 1,
  "projectId": 100
}
```

**URL 参数说明**
| 参数 | 类型 | 必需 | 说明 |
|------|------|------|------|
| groupId | Long | 是 | 小组 ID（路径参数） |

**请求参数说明**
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

---

### 3. 编辑小组

**请求**
```http
PUT /groups/{groupId}
Content-Type: application/json
Authorization: Bearer {token}

{
  "name": "更新后的小组名称",
  "description": "更新后的小组描述",
  "isEnabled": 1
}
```

**URL 参数说明**
| 参数 | 类型 | 必需 | 说明 |
|------|------|------|------|
| groupId | Long | 是 | 小组 ID（路径参数） |

**请求参数说明**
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

## 代码结构变化

### 新增和修改的文件

#### 1. 新增 DTO 类

**GroupAddToProjectDTO.java**
```java
@Data
public class GroupAddToProjectDTO implements Serializable {
    private Long groupId;      // 小组ID
    private Long projectId;    // 项目ID
}
```

**GroupUpdateDTO.java**
```java
@Data
public class GroupUpdateDTO implements Serializable {
    private Long id;           // 小组ID
    private String name;       // 小组名称
    private String description;// 小组描述
    private Integer isEnabled; // 是否启用
}
```

#### 2. 修改 GroupCreateDTO

**原有**
```java
@Data
public class GroupCreateDTO implements Serializable {
    private String name;
    private String description;
    private Long projectId;    // ❌ 移除
}
```

**修改后**
```java
@Data
public class GroupCreateDTO implements Serializable {
    private String name;
    private String description;
    private Integer isEnabled = 1;  // ✅ 添加，默认启用
}
```

#### 3. 修改 IGroupService 接口

新增两个方法：
- `addGroupToProject(token, request)` - 关联小组到项目
- `updateGroup(token, request)` - 编辑小组

#### 4. 修改 GroupServiceImpl 实现

**createGroup 方法变化**
- ❌ 移除项目验证逻辑
- ❌ 移除项目状态检查
- ❌ 移除项目-小组关联逻辑
- ❌ 移除缓存清除逻辑
- ✅ 只创建小组信息记录

**新增 addGroupToProject 方法**
- ✅ 验证小组存在性
- ✅ 验证项目存在性
- ✅ 验证项目未结束
- ✅ 验证小组没有重复关联
- ✅ 创建项目-小组关联
- ✅ 清除相关缓存

**新增 updateGroup 方法**
- ✅ 验证小组存在性
- ✅ 更新小组基本信息
- ✅ 清除所有相关缓存

#### 5. 修改 ProjectGroupMapper

新增方法：
- `selectByGroupId(groupId)` - 根据小组 ID 查询所有关联的项目
- `selectByGroupIdAndProjectId(groupId, projectId)` - 查询指定小组和项目的关联关系

#### 6. 修改 GroupController

新增和修改端点：
```java
// 创建小组
@PostMapping
public ResponseEntity<ResponseVO<GroupVO>> createGroup(...)

// 关联小组到项目
@PostMapping("/{groupId}/add-to-project")
public ResponseEntity<ResponseVO<GroupVO>> addGroupToProject(...)

// 编辑小组
@PutMapping("/{groupId}")
public ResponseEntity<ResponseVO<GroupVO>> updateGroup(...)

// 查询小组列表
@GetMapping
public ResponseEntity<ResponseVO<GroupPageVO>> getAllGroups(...)
```

---

## 使用流程示例

### 场景：创建小组并关联到项目

**步骤 1：创建小组**
```http
POST /groups
{
  "name": "评分小组 A",
  "description": "用于项目 A 的评分",
  "isEnabled": 1
}
```
返回 groupId = 10

**步骤 2：关联小组到项目**
```http
POST /groups/10/add-to-project
{
  "groupId": 10,
  "projectId": 100
}
```

### 场景：编辑小组信息
```http
PUT /groups/10
{
  "name": "评分小组 A - 已更新",
  "description": "新的描述",
  "isEnabled": 0
}
```

---

## 权限控制

所有三个操作（创建、关联、编辑）都需要管理员权限：
- `super_admin` - 超级管理员
- `admin` - 管理员

普通用户和打分用户无法执行这些操作。

---

## 缓存处理

### 缓存清除策略

#### 创建小组
- 不清除任何缓存（因为未关联项目）

#### 关联小组到项目
- 清除 `project_groups_cache:{projectId}`
- 清除该项目下所有打分人员的 `authorized_projects_cache:{userId}`

#### 编辑小组
- 清除该小组关联的所有项目的 `project_groups_cache:{projectId}`
- 清除相关打分人员的 `authorized_projects_cache:{userId}`

---

## 前端调整指南

### 原有前端代码

```javascript
// 创建小组（原来包含项目关联）
const response = await api.post('/groups', {
  name: 'My Group',
  description: 'Description',
  projectId: 100  // ❌ 不需要了
});
```

### 新的前端代码

```javascript
// 步骤 1：创建小组
const createResponse = await api.post('/groups', {
  name: 'My Group',
  description: 'Description',
  isEnabled: 1
});
const groupId = createResponse.data.id;

// 步骤 2：关联到项目
const addResponse = await api.post(`/groups/${groupId}/add-to-project`, {
  groupId: groupId,
  projectId: 100
});

// 步骤 3：编辑小组（如需要）
const updateResponse = await api.put(`/groups/${groupId}`, {
  name: 'Updated Group Name',
  description: 'Updated Description',
  isEnabled: 1
});
```

---

## 迁移检查清单

- [ ] 更新前端 API 调用代码
- [ ] 移除前端传入的 projectId 参数
- [ ] 添加 isEnabled 参数支持
- [ ] 调整前端创建流程（分两步）
- [ ] 测试创建小组功能
- [ ] 测试关联小组到项目功能
- [ ] 测试编辑小组功能
- [ ] 测试权限控制
- [ ] 更新 API 文档
- [ ] 测试缓存清除逻辑

---

## 向后兼容性

⚠️ **此重构不再兼容旧的 API 调用方式**

旧的 API 调用（传入 projectId）将不再有效。前端必须更新为新的两步流程。

---

## 故障排查

### 问题：报错"项目ID不能为空"
**原因**：使用了旧的 API 调用方式
**解决**：分两步调用新 API

### 问题：小组创建成功但没有出现在项目中
**原因**：忘记执行第二步（关联到项目）
**解决**：调用"关联小组到项目" API

### 问题：权限不足错误
**原因**：用户没有管理员权限
**解决**：使用有管理员权限的账户执行操作

---

## 修改文件列表

新增文件：
- [GroupAddToProjectDTO.java](src/main/java/com/eval/gameeval/models/DTO/GroupAddToProjectDTO.java)
- [GroupUpdateDTO.java](src/main/java/com/eval/gameeval/models/DTO/GroupUpdateDTO.java)

修改文件：
- [GroupCreateDTO.java](src/main/java/com/eval/gameeval/models/DTO/GroupCreateDTO.java)
- [IGroupService.java](src/main/java/com/eval/gameeval/service/IGroupService.java)
- [GroupServiceImpl.java](src/main/java/com/eval/gameeval/service/impl/GroupServiceImpl.java)
- [ProjectGroupMapper.java](src/main/java/com/eval/gameeval/mapper/ProjectGroupMapper.java)
- [GroupController.java](src/main/java/com/eval/gameeval/controller/GroupController.java)

---

## 相关业务逻辑

### 小组的生命周期

1. **创建阶段**：创建小组信息
2. **关联阶段**：将小组关联到一个或多个项目
3. **使用阶段**：在项目评分中使用这些小组
4. **编辑阶段**：可以随时编辑小组信息（启用/禁用状态、名称、描述等）

### 关键约束

- 一个小组可以关联到多个项目
- 一个项目可以包含多个小组
- 小组可以在创建后的任何时间关联到项目（只要项目未结束）
- 编辑小组信息对所有关联的项目都有效
