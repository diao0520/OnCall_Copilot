-- phpStudy may default to MyISAM; preserve the global setting and require local transaction semantics.
ALTER TABLE diagnosis_dispatch_lock ENGINE=InnoDB;
ALTER TABLE diagnosis_session ENGINE=InnoDB;
ALTER TABLE diagnosis_request ENGINE=InnoDB;
ALTER TABLE diagnosis_event ENGINE=InnoDB;
ALTER TABLE diagnosis_feedback ENGINE=InnoDB;
