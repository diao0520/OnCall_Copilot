ALTER TABLE managed_user ADD COLUMN permissions_json LONGTEXT NULL COMMENT '显式操作权限列表；NULL 使用角色默认权限，空列表为只读';
