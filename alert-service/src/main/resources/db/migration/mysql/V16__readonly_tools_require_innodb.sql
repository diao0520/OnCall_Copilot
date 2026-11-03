-- MySQL session default is InnoDB; also state the required engine explicitly for existing installations.
ALTER TABLE tool_target ENGINE=InnoDB;
ALTER TABLE tool_call ENGINE=InnoDB;
ALTER TABLE tool_evidence ENGINE=InnoDB;