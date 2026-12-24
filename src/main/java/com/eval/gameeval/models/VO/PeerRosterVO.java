package com.eval.gameeval.models.VO;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record PeerRosterVO(String projectId, boolean enabled, String revision, boolean editable,
                           List<PeerRosterGroup> groups, List<PeerRosterMember> members) {
    public record PeerRosterGroup(String groupId, String name) {}

    public record PeerRosterMember(String userId, String username, String name, boolean available,
                                   @Schema(nullable = true) String groupId, boolean reviewOnly) {}
}
