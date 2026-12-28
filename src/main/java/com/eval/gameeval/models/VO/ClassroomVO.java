package com.eval.gameeval.models.VO;

import java.util.List;

public record ClassroomVO(String id, String name, List<Member> members) {
    public record Member(String id, String username, String name, boolean available) {}
}
