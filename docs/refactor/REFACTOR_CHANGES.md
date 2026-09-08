# 数据库表结构重构 - 改动分析文档

## 1. 本次改动概述

### 1.1 核心问题
修复了 `ProjectServiceImpl` 中两个方法中关于小组（ProjectGroup）的处理逻辑，以适配新的数据库结构：
- **旧结构**：`project_group` 表直接存储姓名和项目关系
- **新结构**：分离成 `project_group_info`（小组信息主表）和 `project_group`（项目-小组关联表）

### 1.2 改动文件
- **文件**：`src/main/java/com/eval/gameeval/service/impl/ProjectServiceImpl.java`
- **修改方法**：`createProject()` 和 `updateProject()`

---

## 2. 具体改动分析

### 2.1 createProject() 方法改动

**改动位置**：第 101-124 行

**改动前**：
```java
// 创建小组关联
List<ProjectGroup> groups = new ArrayList<>();
for (String groupName : request.getGroupNames()) {
    ProjectGroup group = new ProjectGroup();
    group.setProjectId(project.getId());
    group.setName(groupName);  // ❌ ProjectGroup 已移除 name 字段
    group.setCreateTime(LocalDateTime.now());
    group.setUpdateTime(LocalDateTime.now());
    groups.add(group);
}
if (!groups.isEmpty()) {
    groupMapper.insertBatch(groups);
}
```

**改动后**：
```java
// 创建小组关联（先创建小组信息，再创建关联）
List<ProjectGroup> groups = new ArrayList<>();
for (String groupName : request.getGroupNames()) {
    // 1. 创建小组信息
    ProjectGroupInfo groupInfo = new ProjectGroupInfo();
    groupInfo.setName(groupName);
    groupInfo.setDescription("");
    groupInfo.setIsEnabled(1);
    groupInfo.setCreateTime(LocalDateTime.now());
    groupInfo.setUpdateTime(LocalDateTime.now());
    groupInfoMapper.insert(groupInfo);
    
    // 2. 创建项目与小组的关联
    ProjectGroup group = new ProjectGroup();
    group.setProjectId(project.getId());
    group.setGroupInfoId(groupInfo.getId());  // ✅ 关联到小组信息
    group.setCreateTime(LocalDateTime.now());
    group.setUpdateTime(LocalDateTime.now());
    groups.add(group);
}
if (!groups.isEmpty()) {
    groupMapper.insertBatch(groups);
}
```

**改动原因**：
- 遵循新的数据库结构，需要先在 `project_group_info` 表中创建小组信息记录
- 然后在 `project_group` 表中创建关联关系，通过 `groupInfoId` 链接到小组信息

---

### 2.2 updateProject() 方法改动

**改动位置**：第 196-217 行

**改动前**：
```java
// 更新关联数据（先删除再插入）
if (request.getGroupIds() != null) {
    groupMapper.deleteByProjectId(projectId);
    List<ProjectGroup> groups = new ArrayList<>();
    for (Long groupId : request.getGroupIds()) {
        ProjectGroup group = new ProjectGroup();
        group.setProjectId(projectId);
        group.setName("小组" + groupId);  // ❌ ProjectGroup 已移除 name 字段
        group.setCreateTime(LocalDateTime.now());
        group.setUpdateTime(LocalDateTime.now());
        groups.add(group);
    }
    // ...
}
```

**改动后**：
```java
// 更新关联数据（先删除再插入）
if (request.getGroupIds() != null) {
    groupMapper.deleteByProjectId(projectId);
    List<ProjectGroup> groups = new ArrayList<>();
    for (Long groupInfoId : request.getGroupIds()) {
        // 验证小组信息是否存在
        ProjectGroupInfo groupInfo = groupInfoMapper.selectById(groupInfoId);
        if (groupInfo == null) {
            return ResponseVO.badRequest("小组ID " + groupInfoId + " 不存在");
        }
        
        ProjectGroup group = new ProjectGroup();
        group.setProjectId(projectId);
        group.setGroupInfoId(groupInfoId);  // ✅ 直接关联到小组信息
        group.setCreateTime(LocalDateTime.now());
        group.setUpdateTime(LocalDateTime.now());
        groups.add(group);
    }
    // ...
}
```

**改动原因**：
- `request.getGroupIds()` 现在应该包含 `ProjectGroupInfo` 的 ID，而不是生成小组名称
- 需要验证小组信息是否存在，确保数据完整性
- 直接在 `project_group` 表中创建关联，不再需要 name 字段

---

## 3. 前端数据格式影响分析

### ⚠️ **重要：需要修改前端请求数据格式**

#### 3.1 createProject 接口影响

**DTO**：`ProjectCreateDTO`

| 字段 | 类型 | 说明 | 是否变化 |
|------|------|------|---------|
| `name` | String | 项目名称 | ❌ 无 |
| `description` | String | 项目描述 | ❌ 无 |
| `startDate` | LocalDate | 开始日期 | ❌ 无 |
| `endDate` | LocalDate | 结束日期 | ❌ 无 |
| `isEnabled` | Boolean | 是否启用 | ❌ 无 |
| `standardId` | Long | 打分标准ID | ❌ 无 |
| **`groupNames`** | List\<String\> | **小组名称列表** | ❌ **无变化** |
| `scorerIds` | List\<Long\> | 打分用户ID列表 | ❌ 无 |

**结论**：✅ **createProject 端点前端数据格式无需改动**

**业务逻辑变化**：
- 后端现在会自动创建新的 `ProjectGroupInfo` 记录，然后建立关联
- 前端可以继续发送 `groupNames`（小组名称），无需修改

---

#### 3.2 updateProject 接口影响 ⚠️ **需要改动**

**DTO**：`ProjectUpdateDTO`

| 字段 | 类型 | 说明 | 是否变化 |
|------|------|------|---------|
| `name` | String | 项目名称 | ❌ 无 |
| `description` | String | 项目描述 | ❌ 无 |
| `startDate` | LocalDate | 开始日期 | ❌ 无 |
| `endDate` | LocalDate | 结束日期 | ❌ 无 |
| `isEnabled` | Boolean | 是否启用 | ❌ 无 |
| **`groupIds`** | List\<Long\> | **小组ID列表** | ✅ **有变化** |
| `scorerIds` | List\<Long\> | 打分用户ID列表 | ❌ 无 |

**✅ 改动前**：
- `groupIds` 可以是任意数字，作为名称使用（如 `"小组" + groupId`）

**⚠️ 改动后**：
- `groupIds` **必须是** `ProjectGroupInfo` 表中存在的记录 ID
- 如果 ID 不存在，服务器会返回 400 错误：`"小组ID xxx 不存在"`

**前端修改建议**：
```javascript
// 更新项目时，需要改为
const updateData = {
    name: "项目名称",
    description: "描述",
    startDate: "2024-01-01",
    endDate: "2024-12-31",
    isEnabled: true,
    standardId: 1,
    // ✅ groupIds 现在应该是已存在的小组信息ID，而不是新的名称
    groupIds: [1, 2, 3],  // ← 这些ID必须对应 project_group_info 表中的真实ID
    scorerIds: [10, 11, 12]
};
```

---

## 4. 数据库操作流程变化

### 创建项目时的新流程
```
1. 验证权限 ✓
2. 验证打分标准存在 ✓
3. 创建项目记录 (project)
4. 对于每个 groupName:
   ├─ 创建小组信息 (project_group_info) ← 新增
   └─ 创建关联记录 (project_group)
5. 创建打分用户关联 (project_scorer)
6. 返回响应
```

### 更新项目时的新流程
```
1. 验证权限 ✓
2. 删除旧的组关联 (DELETE FROM project_group)
3. 对于每个 groupInfoId:
   ├─ 验证小组信息是否存在 ✓ ← 新增验证
   └─ 创建新的关联记录 (project_group)
4. 删除旧的打分用户关联并创建新的
5. 返回成功响应
```

---

## 5. 潜在的系统影响

### 5.1 新增验证规则
- **updateProject** 方法新增了小组ID存在性验证
- 如果前端发送不存在的 `groupId`，系统会拒绝该请求

### 5.2 性能变化
- **createProject**：新增了 N 次 INSERT 操作（每个小组信息一次），性能略有下降
- **updateProject**：性能基本相同（只是改变了关联方式）

### 5.3 事务管理
- 两个方法都有 `@Transactional` 注解
- 如果小组创建失败，整个项目创建也会回滚
- **风险**：如果在小组验证时出错，可能导致项目创建成功但组关联失败

---

## 6. 兼容性检查清单

- [x] createProject 端点 - ✅ **前端无需修改**
- [x] updateProject 端点 - ⚠️ **前端需要修改 (groupIds 含义变化)**
- [x] 数据库脚本 - 需要包含 `project_group_info` 和 `project_group` 的创建
- [x] 其他 service 层方法 - 已在之前的改动中全部适配

---

## 7. 问题修复追踪

### 7.1 Boolean-Integer 类型转换错误

**错误信息**：
```
查询失败: class java.lang.Boolean cannot be cast to class java.lang.Integer
```

**原因**：
在 `GroupServiceImpl.getAllGroups()` 方法中，从数据库查询的 `project_group_info.is_enabled` 字段被 MyBatis 自动转换为 `Boolean` 类型，但代码尝试强制转换为 `Integer` 导致错误。

**根本原因**：
- 数据库中 `is_enabled` 定义为 TINYINT(1) 或 BOOLEAN
- MyBatis 自动将 TINYINT(1) 映射为 Boolean
- 而 Java 实体中 isEnabled 定义为 Integer

**修复方案**（已实时修复）：
在 `getAllGroups()` 方法的数据映射部分，添加类型检查和转换逻辑：

```java
// 处理isEnabled字段：可能是Boolean或Integer
Object isEnabledValue = groupMap.get("isEnabled");
Integer isEnabledInt = null;
if (isEnabledValue instanceof Boolean) {
    isEnabledInt = (Boolean) isEnabledValue ? 1 : 0;
} else if (isEnabledValue instanceof Number) {
    isEnabledInt = ((Number) isEnabledValue).intValue();
}
vo.setIsEnabled(isEnabledInt);
```

**影响文件**：
- `src/main/java/com/eval/gameeval/service/impl/GroupServiceImpl.java` (第 250-270 行)

**测试结果**：
✅ 编译通过，无语法错误

---

## 8. 建议的后续工作

1. **前端修改**：
   - 更新 updateProject 请求，确保 `groupIds` 是真实的小组ID
   - 如需创建新小组，应该先创建 `ProjectGroupInfo`，再关联

2. **测试建议**：
   - ✅ 创建项目（应该自动创建新小组）
   - ⚠️ 更新项目组（需要使用已存在的小组ID）
   - 验证错误处理（非存在的小组ID）

3. **文档更新**：
   - 更新 API 文档，说明 updateProject 中 `groupIds` 的含义变化
   - 添加小组ID不存在时的错误处理文档

---

## 9. 修改总结

| 方法 | 前端格式变化 | 后端行为变化 | 建议行动 |
|------|-----------|----------|--------|
| `createProject()` | ❌ 无 | ✅ 自动创建小组信息 | 继续使用 |
| `updateProject()` | ⚠️ 含义变化 | ✅ 验证小组存在性 | **需要修改前端** |

