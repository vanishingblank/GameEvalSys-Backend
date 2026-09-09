# 打分标准分类化 API 变更说明

## 1. 变更范围

本次仅变更打分标准业务，不修改接口路径：

- `POST /scoring-standards` 创建打分标准
- `GET /scoring-standards` 打分标准分页查询
- `GET /scoring-standards/{standardId}` 打分标准详情
- `PUT /scoring-standards/{standardId}` 编辑打分标准

认证头保持不变：

- `Authorization: Bearer {token}`

## 2. 数据结构变更

### 2.1 创建接口请求体变更

新增分类层级字段 `categories`，每个分类下包含指标列表。

```json
{
  "name": "软件工程课程答辩标准",
  "categories": [
    {
      "name": "项目",
      "description": "关注项目质量",
      "indicators": [
        {
          "name": "创新性",
          "description": "方案创新与亮点",
          "minScore": 0,
          "maxScore": 20
        },
        {
          "name": "可维护性",
          "description": "代码结构与可读性",
          "minScore": 0,
          "maxScore": 20
        }
      ]
    },
    {
      "name": "答辩者",
      "description": "关注展示与表达",
      "indicators": [
        {
          "name": "答辩思维",
          "description": "逻辑清晰度",
          "minScore": 0,
          "maxScore": 30
        },
        {
          "name": "声音洪亮",
          "description": "表达状态",
          "minScore": 0,
          "maxScore": 10
        }
      ]
    }
  ]
}
```

兼容说明：

- 为兼容旧前端，`POST /scoring-standards` 仍支持旧字段 `indicators`。
- 当仅传 `indicators` 时，后端会自动生成一个分类 `默认分类` 并挂载这些指标。

### 2.2 编辑接口请求体变更

`PUT /scoring-standards/{standardId}` 使用 `categories` 作为指标更新入口。

- 分类 `id` 有值且存在：更新分类
- 分类 `id` 为空或不存在：新增分类
- 指标 `id` 有值且存在：更新指标
- 指标 `id` 为空或不存在：新增指标
- 请求中未出现的旧分类/旧指标：删除

```json
{
  "name": "软件工程课程答辩标准(2026版)",
  "categories": [
    {
      "id": 10,
      "name": "项目",
      "description": "更新后的项目评价维度",
      "indicators": [
        {
          "id": 100,
          "name": "创新性",
          "description": "方案创新程度",
          "minScore": 0,
          "maxScore": 25
        },
        {
          "name": "文档完整性",
          "description": "设计文档和交付文档",
          "minScore": 0,
          "maxScore": 10
        }
      ]
    },
    {
      "name": "答辩者",
      "description": "新增分类",
      "indicators": [
        {
          "name": "临场反应",
          "description": "问答表现",
          "minScore": 0,
          "maxScore": 20
        }
      ]
    }
  ]
}
```

### 2.3 查询接口响应体变更

`GET /scoring-standards` 与 `GET /scoring-standards/{standardId}` 的单条标准对象新增 `categories` 字段。

响应中仍保留扁平化字段 `indicators`，并新增 `indicator.categoryId`，便于旧前端平滑迁移。

```json
{
  "code": 200,
  "message": "查询成功",
  "data": {
    "id": 1,
    "name": "软件工程课程答辩标准",
    "createTime": "2026-04-17 11:20:30",
    "indicators": [
      {
        "id": 100,
        "categoryId": 10,
        "name": "创新性",
        "description": "方案创新程度",
        "minScore": 0,
        "maxScore": 25
      }
    ],
    "categories": [
      {
        "id": 10,
        "name": "项目",
        "description": "关注项目质量",
        "sort": 0,
        "indicators": [
          {
            "id": 100,
            "categoryId": 10,
            "name": "创新性",
            "description": "方案创新程度",
            "minScore": 0,
            "maxScore": 25
          }
        ]
      }
    ]
  }
}
```

## 3. 迁移建议

1. 前端创建与编辑页面改为分组录入（分类下维护指标）。
2. 优先读取 `categories` 渲染分组视图，兼容期可保留 `indicators` 旧逻辑。
3. 旧数据可通过数据库迁移脚本自动回填到 `默认分类`。

## 4. 数据库脚本位置

- 迁移脚本：`src/main/resources/db/devDataTransfer/20260417_scoring_standard_add_indicator_category.sql`
- 初始化结构：`src/main/resources/db/sql.sql`
