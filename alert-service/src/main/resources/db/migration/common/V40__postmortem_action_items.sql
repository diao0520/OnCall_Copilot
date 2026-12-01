CREATE TABLE postmortem_action_item (
  revision_id VARCHAR(36) NOT NULL COMMENT '所属复盘修订ID',
  item_id VARCHAR(36) NOT NULL COMMENT '修订间保持的行动项ID',
  position_no INT NOT NULL COMMENT '行动项在当前修订中的显示顺序，从零开始',
  title VARCHAR(500) NOT NULL COMMENT '人工登记的行动内容',
  owner_id VARCHAR(100) NOT NULL COMMENT '登记时有源事件范围权限的负责人账号',
  due_date DATE NOT NULL COMMENT '行动截止日，不含时区',
  status VARCHAR(20) NOT NULL COMMENT '人工登记的OPEN IN_PROGRESS DONE CANCELLED状态',
  PRIMARY KEY (revision_id, item_id),
  UNIQUE (revision_id, position_no),
  FOREIGN KEY (revision_id) REFERENCES postmortem_revision(id)
) COMMENT '逐修订保存的结构化复盘行动项';
