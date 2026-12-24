package com.eval.gameeval.service;

import com.eval.gameeval.models.DTO.Project.PeerRosterRequest;
import com.eval.gameeval.models.VO.PeerRosterVO;

public interface PeerRosterService {
    PeerRosterVO get(Long projectId);
    PeerRosterVO save(Long projectId, PeerRosterRequest request);
}
