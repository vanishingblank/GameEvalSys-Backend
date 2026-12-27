package com.eval.gameeval.service;

import com.eval.gameeval.models.DTO.Submission.SubmissionCreateDTO;
import com.eval.gameeval.models.DTO.Submission.SubmissionHistoryQueryDTO;
import com.eval.gameeval.models.DTO.Submission.SubmissionUploadCallbackDTO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.SubmissionHistoryPageVO;
import com.eval.gameeval.models.VO.SubmissionProjectVO;
import com.eval.gameeval.models.VO.SubmissionRecordVO;
import com.eval.gameeval.models.VO.SubmissionScoreVO;

import java.io.InputStream;
import java.util.List;

public interface ISubmissionService {
    record Download(String name, long size, InputStream input) {}

    ResponseVO<Download> download(Long userId, Long submissionId, String fileType);

    ResponseVO<List<SubmissionProjectVO>> getMySubmissionProjects(Long currentUserId);

    ResponseVO<SubmissionRecordVO> getMySubmission(Long currentUserId, Long projectId);

    ResponseVO<SubmissionRecordVO> createSubmission(Long currentUserId, SubmissionCreateDTO request);

    ResponseVO<SubmissionHistoryPageVO> getMySubmissionHistory(Long currentUserId, SubmissionHistoryQueryDTO query);

    ResponseVO<SubmissionScoreVO> getMySubmissionScore(Long currentUserId, Long submissionId);

    ResponseVO<SubmissionRecordVO> handleUploadCallback(SubmissionUploadCallbackDTO request);
}
