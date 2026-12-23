# 打分标准前端请求参数迁移清单

## 1. 迁移目标

打分标准从“扁平指标结构”迁移为“分类 + 指标嵌套结构”。

- 旧结构核心：`indicators[]`
- 新结构核心：`categories[].indicators[]`

后端兼容说明：

- 创建接口 `POST /scoring-standards` 仍兼容旧字段 `indicators`。
- 更新接口 `PUT /scoring-standards/{standardId}` 以 `categories` 为主。

## 2. 请求参数映射表

### 2.1 创建接口映射

接口：`POST /scoring-standards`

| 旧字段路径 | 新字段路径 | 是否必填 | 迁移规则 |
| --- | --- | --- | --- |
| `name` | `name` | 是 | 保持不变 |
| `indicators` | `categories[].indicators[]` | 是（至少1个指标） | 将旧 `indicators` 归并到一个分类下，例如 `默认分类` |
| `indicators[].name` | `categories[].indicators[].name` | 是 | 保持不变 |
| `indicators[].description` | `categories[].indicators[].description` | 否 | 保持不变 |
| `indicators[].minScore` | `categories[].indicators[].minScore` | 是 | 保持不变 |
| `indicators[].maxScore` | `categories[].indicators[].maxScore` | 是 | 保持不变 |
| 无 | `categories[].name` | 是 | 新增，分类名称 |
| 无 | `categories[].description` | 否 | 新增，分类描述 |

旧请求示例：

```json
{
  "name": "软件工程评分标准",
  "indicators": [
    {
      "name": "创新性",
      "description": "方案创新",
      "minScore": 0,
      "maxScore": 20
    },
    {
      "name": "可维护性",
      "description": "代码质量",
      "minScore": 0,
      "maxScore": 20
    }
  ]
}
```

新请求示例：

```json
{
  "name": "软件工程评分标准",
  "categories": [
    {
      "name": "项目",
      "description": "项目质量评价",
      "indicators": [
        {
          "name": "创新性",
          "description": "方案创新",
          "minScore": 0,
          "maxScore": 20
        },
        {
          "name": "可维护性",
          "description": "代码质量",
          "minScore": 0,
          "maxScore": 20
        }
      ]
    }
  ]
}
```

### 2.2 更新接口映射

接口：`PUT /scoring-standards/{standardId}`

| 旧字段路径 | 新字段路径 | 是否必填 | 迁移规则 |
| --- | --- | --- | --- |
| `name` | `name` | 否 | 保持不变 |
| `indicators` | `categories[].indicators[]` | 否 | 推荐改为分类结构 |
| `indicators[].id` | `categories[].indicators[].id` | 否 | 有值表示更新，无值表示新增 |
| 无 | `categories[].id` | 否 | 有值表示更新分类，无值表示新增分类 |
| 无 | `categories[].name` | 是 | 分类名称 |
| 无 | `categories[].description` | 否 | 分类描述 |

更新策略（后端逻辑）：

1. 请求里有、且带 `id` 的分类/指标：更新。
2. 请求里有、但不带 `id` 的分类/指标：新增。
3. 数据库中有、但请求中缺失的分类/指标：删除。
4. 请求里传了正数 `id`，但不属于当前标准：返回业务错误。

### 2.3 查询接口响应映射

接口：

- `GET /scoring-standards`
- `GET /scoring-standards/{standardId}`

| 旧响应字段 | 新响应字段 | 说明 |
| --- | --- | --- |
| `indicators[]` | `indicators[]` | 继续保留（兼容旧前端） |
| 无 | `categories[]` | 新增分类化结构 |
| 无 | `indicators[].categoryId` | 新增，标识指标所属分类 |

建议前端读取优先级：

1. 优先读取 `categories` 渲染分组 UI。
2. 兼容期保留 `indicators` 读取逻辑。

## 3. 前端改造检查清单

1. 创建页：改为“分类 + 指标”的嵌套编辑器。
2. 更新页：支持分类与指标的新增、编辑、删除（保留 `id` 回传）。
3. 详情页：优先使用 `categories` 渲染。
4. 兼容期：若无 `categories`，回退使用 `indicators`。
5. 联调阶段：确保 `Authorization` 头保持 `Bearer {token}`。

## 4. 最小改造参考（旧结构转新结构）

```javascript
function oldToNewCreatePayload(oldPayload) {
  return {
    name: oldPayload.name,
    categories: [
      {
        name: '默认分类',
        description: '',
        indicators: (oldPayload.indicators || []).map((item) => ({
          name: item.name,
          description: item.description || '',
          minScore: item.minScore,
          maxScore: item.maxScore,
        })),
      },
    ],
  };
}
```
