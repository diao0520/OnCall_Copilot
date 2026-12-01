package io.oncall.alert.policy;

/** Incident-owned writes executed within the relation policy's transaction. */
public interface AutomaticRelationIncidentWrites {
  void insertAutomaticRelation(String id, String left, String right);

  void timeline(String id, String type, String summary, String actor, String relationId);
}
