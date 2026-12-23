# Bug 修复报告：Redis缓存小组IDs清除问题

**报告日期**: 2026年3月18日  
**问题模块**: 项目小组关联管理 (ProjectService, GroupService)  
**严重等级**: 🔴 高

---

## 问题描述

更新项目的关联小组IDs时，Redis缓存的清除操作未能完全成功。导致第二次修改同一项目时，获取到的小组IDs仍然包含已被删除的小组信息。

### 现象
1. 第一次更新项目小组关联 ✅ 正常
2. 第二次更新同一项目时 ❌ 仍然看到被删除的小组IDs

---

## 根本原因分析

### 问题1️⃣：GroupIds 字段映射错误

**文件**: `ProjectServiceImpl.java`

**错误位置** (多处出现):
- `getAuthorizedProjects()` 第457行
- 其他获取小组列表的方法

**错误代码**:
```java
// ❌ 错误：使用了 ProjectGroup::getId (主键)
List<Long> groupIds = groups.stream()
    .map(ProjectGroup::getId)  // 这是PK，不是小组Info的ID
    .collect(Collectors.toList());
```

**正确做法**:
```java
// ✅ 正确：应该使用 ProjectGroup::getGroupInfoId
List<Long> groupIds = groups.stream()
    .map(ProjectGroup::getGroupInfoId)  // 获取真实的小组信息ID
    .collect(Collectors.toList());
```

**影响**: 获取到的groupIds数据不准确，导致缓存键值错位

---

### 问题2️⃣：缓存清除不完全

**文件**: `ProjectServiceImpl.java`

**缺陷**: 更新项目小组关联时的缓存清除逻辑不完整

**当前代码**:
```java
public void updateProject(ProjectDTO projectDTO) {
    // ... 业务逻辑 ...
    
    // 清除项目的小组缓存
    redisTemplate.delete("project:" + projectDTO.getId() + ":groups");
    
    // ❌ 缺失：没有清除所有持有该项目的用户的授权缓存
}
```

**问题**: 
- 虽然清除了项目的小组列表缓存
- 但用户授权项目列表缓存 (`user:{userId}:authorizedProjects`) 仍然存在
- 当用户获取授权项目时，会直接返回缓存中的旧数据，包含被删除的小组信息

**数据流**:
```
用户查询 → 检查缓存 "user:{userId}:authorizedProjects" 
  → 缓存命中（旧数据）→ 返回包含已删除小组的项目信息 ❌
```

---

## 修复方案

### 修复1：修正所有的 GroupIds 映射

**更改位置**:
1. `ProjectServiceImpl.getAuthorizedProjects()` - 第457行
2. 所有使用 `ProjectGroup::getId` 的地方改为 `ProjectGroup::getGroupInfoId`

**涉及方法**:
- `getAuthorizedProjects()`
- `getProjectGroups()`
- 其他相关映射操作

### 修复2：添加缓存级联清除

在更新项目小组关联后，需要清除所有关联用户的授权缓存：

**修改方法**: 
1. `ProjectServiceImpl.updateProject()` - 更新项目时
2. `ProjectServiceImpl.endProject()` - 项目结束时
3. `GroupServiceImpl.createGroup()` - 创建新小组时
4. `GroupServiceImpl` 的删除/更新方法

**修复代码示例**:
```java
public void updateProject(ProjectDTO projectDTO) {
    ProjectEntity projectEntity = projectMapper.selectByPrimaryKey(projectDTO.getId());
    
    // 获取旧的小组ID集合
    List<ProjectGroup> oldGroups = projectGroupMapper.getByProjectId(projectDTO.getId());
    Set<Long> oldUserIds = oldGroups.stream()
        .flatMap(g -> userMapper.getByGroupId(g.getGroupInfoId()).stream()
            .map(UserEntity::getId))
        .collect(Collectors.toSet());
    
    // 执行业务逻辑更新项目和小组关联
    // ... 更新代码 ...
    
    // 清除缓存
    redisTemplate.delete("project:" + projectDTO.getId() + ":groups"); // 项目小组缓存
    
    // ✅ 清除所有受影响用户的授权缓存
    for (Long userId : oldUserIds) {
        redisTemplate.delete("user:" + userId + ":authorizedProjects");
    }
    
    // 清除新小组关联的用户缓存
    List<ProjectGroup> newGroups = projectGroupMapper.getByProjectId(projectDTO.getId());
    newGroups.stream()
        .flatMap(g -> userMapper.getByGroupId(g.getGroupInfoId()).stream()
            .map(UserEntity::getId))
        .forEach(userId -> redisTemplate.delete("user:" + userId + ":authorizedProjects"));
}
```

---

## 受影响的方法清单

| 文件 | 方法名 | 问题类型 | 优先级 |
|------|--------|---------|--------|
| ProjectServiceImpl | `updateProject()` | 缺少缓存清除 | 🔴 高 |
| ProjectServiceImpl | `endProject()` | 缺少缓存清除 | 🔴 高 |
| ProjectServiceImpl | `getAuthorizedProjects()` | GroupIds映射错误 | 🔴 高 |
| ProjectServiceImpl | `getProjectGroups()` | GroupIds映射错误 | 🔴 高 |
| GroupServiceImpl | `createGroup()` | 缺少缓存清除 | 🟡 中 |
| GroupServiceImpl | `updateGroup()` | 可能缺少缓存清除 | 🟡 中 |
| GroupServiceImpl | `deleteGroup()` | 可能缺少缓存清除 | 🟡 中 |

---

## 验证步骤

### 测试场景1：修改项目小组关联
```
1. 创建项目P1，关联小组 [G1, G2, G3]
2. 用户U1查询授权项目 → 应显示 [G1, G2, G3] ✓
3. 修改项目P1，关联小组改为 [G1, G2]
4. 用户U1查询授权项目 → 应显示 [G1, G2]，**不应包含G3** ✓
```

### 测试场景2：第二次修改
```
1. 再次修改项目P1，关联小组改为 [G1]
2. 用户U1查询授权项目 → 应显示 [G1]，**不应包含G2或G3** ✓
```

---

## 后续建议

1. **添加缓存预热**：项目初始化时预加载授权数据
2. **使用缓存失效通知**：考虑使用事件驱动清除缓存，而非硬编码
3. **缓存版本控制**：为缓存键添加版本号，支持灰度更新
4. **监控缓存一致性**：添加定期检查机制验证缓存与数据库一致性
5. **单元测试**: 为缓存操作添加完整的单元测试

---

## 更新日志

- **2026-03-18**: 初次报告，识别问题根源并提出修复方案

---

## 后续性能收口

- [x] `ProjectServiceImpl` 中项目创建/编辑的小组校验改为批量按 ID 读取 `project_group_info`，避免逐条查询。
- [x] `GroupServiceImpl` 中项目小组缓存重建与项目小组列表组装改为批量按 ID 读取 `project_group_info`，避免循环单查。
- [x] `ProjectStatisticsServiceImpl` 中导出与未完成打分评委明细预加载小组名称，避免在导出循环里重复查 `project_group_info`。
- [x] `ProjectGroupInfoMapper` 增加批量 `selectByIds`，统一支撑小组信息批量读取。
