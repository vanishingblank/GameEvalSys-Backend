package com.eval.gameeval.service;

import com.eval.gameeval.models.DTO.Submission.SubmissionGradingQueryDTO;
import com.eval.gameeval.models.DTO.Submission.SubmissionReturnRequest;
import com.eval.gameeval.models.DTO.Submission.SubmissionScoreRequest;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.SubmissionPageVO;
import com.eval.gameeval.models.VO.SubmissionRecordVO;
import com.eval.gameeval.models.VO.SubmissionScoreVO;
import com.eval.gameeval.models.VO.SubmissionStatsVO;

public interface ISubmissionGradingService {
    ResponseVO<SubmissionPageVO> getGradingList(Long currentUserId, SubmissionGradingQueryDTO query);

    ResponseVO<SubmissionStatsVO> getGradingStats(Long currentUserId, Long projectId);

    ResponseVO<SubmissionRecordVO> getGradingDetail(Long currentUserId, Long submissionId);

    ResponseVO<SubmissionScoreVO> getAiScore(Long currentUserId, Long submissionId);

    ResponseVO<SubmissionScoreVO> retryAiScore(Long currentUserId, Long submissionId, long failedRunId);

    ResponseVO<SubmissionScoreVO> saveScore(Long currentUserId, Long submissionId, SubmissionScoreRequest request);

    ResponseVO<SubmissionScoreVO> finalizeScore(Long currentUserId, Long submissionId, SubmissionScoreRequest request);

    ResponseVO<SubmissionScoreVO> returnSubmission(Long currentUserId, Long submissionId,
                                                   SubmissionReturnRequest request);
}
