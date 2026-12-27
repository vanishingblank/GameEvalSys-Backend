package com.eval.gameeval.models;

/** AI 评分内容版本所依赖的字段，提交实体和教师列表共享同一套摘要算法。 */
public interface SubmissionInput {
    Long getProjectId();
    Integer getSubmitCount();
    String getDescription();
    String getFilePath();
    String getFileHash();
    Long getFileSize();
    String getFileOriginalName();
    String getPptPath();
    String getPptHash();
    Long getPptSize();
    String getPptOriginalName();
}
