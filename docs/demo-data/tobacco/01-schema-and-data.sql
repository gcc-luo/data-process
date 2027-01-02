-- ============================================================
-- 烟草行业数据治理演示库：tobacco_demo
-- 架构：ODS 原始层 → DWD 明细层 → DWS 汇总层 → ADS 应用层
-- 业务域：烟叶种植 / 卷烟生产 / 质量管理 / 销售营销 / 仓储物流 / 专卖管理 / 供应商
-- 用途：数据源、数据对象、数据字典、主数据、处理任务、血缘、数据服务、BI 等模块的演示数据
-- ============================================================
SET NAMES utf8mb4;
SET FOREIGN_KEY_CHECKS = 0;

DROP TABLE IF EXISTS ods_yly_planting_record;
DROP TABLE IF EXISTS ods_yly_purchase_contract;
DROP TABLE IF EXISTS ods_prod_batch;
DROP TABLE IF EXISTS ods_prod_equipment_status;
DROP TABLE IF EXISTS ods_qc_inspection;
DROP TABLE IF EXISTS ods_qc_nonconformance;
DROP TABLE IF EXISTS ods_sale_order;
DROP TABLE IF EXISTS ods_sale_dealer;
DROP TABLE IF EXISTS ods_wms_inventory;
DROP TABLE IF EXISTS ods_wms_outbound;
DROP TABLE IF EXISTS ods_mono_permit;
DROP TABLE IF EXISTS ods_mono_case;
DROP TABLE IF EXISTS ods_supplier_master;
DROP TABLE IF EXISTS ods_material_issue;
DROP TABLE IF EXISTS dwd_yly_planting_detail;
DROP TABLE IF EXISTS dwd_prod_batch_detail;
DROP TABLE IF EXISTS dwd_qc_inspection_detail;
DROP TABLE IF EXISTS dwd_sale_order_detail;
DROP TABLE IF EXISTS dwd_wms_stock_detail;
DROP TABLE IF EXISTS dws_yly_region_month;
DROP TABLE IF EXISTS dws_prod_brand_month;
DROP TABLE IF EXISTS dws_sale_channel_month;
DROP TABLE IF EXISTS dws_qc_pass_rate_month;
DROP TABLE IF EXISTS dws_wms_turnover_month;
DROP TABLE IF EXISTS ads_sale_dashboard;
DROP TABLE IF EXISTS ads_brand_profit_rank;
DROP TABLE IF EXISTS ads_region_performance;
DROP TABLE IF EXISTS ads_quality_alert;
DROP TABLE IF EXISTS dim_brand;
DROP TABLE IF EXISTS dim_region;
DROP TABLE IF EXISTS dim_product;
DROP TABLE IF EXISTS dim_dealer;

-- ============================================================
-- 1. ODS 原始层：烟叶种植
-- ============================================================
CREATE TABLE ods_yly_planting_record (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '记录ID',
  contract_no VARCHAR(32) NOT NULL COMMENT '种植合同号',
  farmer_code VARCHAR(32) NOT NULL COMMENT '烟农编号',
  farmer_name VARCHAR(64) COMMENT '烟农姓名',
  region_code VARCHAR(16) COMMENT '产区编码',
  region_name VARCHAR(64) COMMENT '产区名称',
  county_name VARCHAR(64) COMMENT '县市',
  tobacco_variety VARCHAR(32) COMMENT '烟叶品种',
  planting_area_mu DECIMAL(12,2) COMMENT '种植面积(亩)',
  yield_kg DECIMAL(12,2) COMMENT '交售量(公斤)',
  grade_level VARCHAR(16) COMMENT '烟叶等级',
  purchase_price DECIMAL(10,2) COMMENT '收购均价(元/公斤)',
  planting_date DATE COMMENT '移栽日期',
  harvest_date DATE COMMENT '采收日期',
  create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='烟叶种植收购原始记录';

INSERT INTO ods_yly_planting_record
(contract_no,farmer_code,farmer_name,region_code,region_name,county_name,tobacco_variety,planting_area_mu,yield_kg,grade_level,purchase_price,planting_date,harvest_date) VALUES
('HT20260001','YG100001','张建国','YN-KM','云南昆明','禄劝县','云烟87',120.50,15620.00,'C1F',28.60,'2026-02-15','2026-07-20'),
('HT20260002','YG100002','李秀兰','YN-KM','云南昆明','寻甸县','云烟87',98.20,12480.50,'C2F',26.40,'2026-02-18','2026-07-22'),
('HT20260003','YG100003','王德福','YN-YX','云南玉溪','红塔区','红大',150.00,19250.00,'B1F',32.10,'2026-02-10','2026-07-18'),
('HT20260004','YG100004','赵明华','YN-YX','云南玉溪','通海县','K326',135.80,17120.00,'C1F',29.80,'2026-02-12','2026-07-19'),
('HT20260005','YG100005','陈国强','YN-QJ','云南曲靖','麒麟区','云烟87',210.00,26400.00,'C2F',25.90,'2026-02-08','2026-07-15'),
('HT20260006','YG100006','刘桂芳','YN-QJ','云南曲靖','宣威市','云烟85',185.40,23180.00,'C3F',24.30,'2026-02-09','2026-07-16'),
('HT20260007','YG100007','杨兆兴','GZ-ZY','贵州遵义','播州区','K326',176.20,21850.00,'B2F',30.50,'2026-02-20','2026-07-25'),
('HT20260008','YG100008','周文斌','GZ-ZY','贵州遵义','湄潭县','云烟87',142.60,17920.00,'C1F',28.90,'2026-02-22','2026-07-26'),
('HT20260009','YG100009','吴海涛','HN-CS','湖南长沙','宁乡市','湘烟7号',118.30,14980.00,'C2F',27.20,'2026-02-25','2026-07-28'),
('HT20260010','YG100010','郑建军','HN-CS','湖南长沙','浏阳市','湘烟7号',132.80,16840.00,'C1F',29.10,'2026-02-26','2026-07-29'),
('HT20260011','YG100011','孙丽娟','SD-WF','山东潍坊','诸城市','中烟100',165.00,20150.00,'B1F',31.40,'2026-03-01','2026-08-02'),
('HT20260012','YG100012','马晓东','SD-WF','山东潍坊','安丘市','中烟100',148.70,18220.00,'C1F',28.30,'2026-03-02','2026-08-03'),
('HT20260013','YG100013','胡志强','FJ-NP','福建南平','建瓯市','翠碧1号',108.40,13260.00,'C2F',26.80,'2026-02-28','2026-07-30'),
('HT20260014','YG100014','林月娥','FJ-NP','福建南平','浦城县','翠碧1号',96.50,11940.00,'C3F',25.10,'2026-03-01','2026-07-31'),
('HT20260015','YG100015','高建华','YN-YX','云南玉溪','澄江市','红大',172.30,22680.00,'B1F',33.20,'2026-02-11','2026-07-17'),
('HT20260016','YG100016','黄志明','YN-KM','云南昆明','石林县','云烟87',205.60,25940.00,'C1F',29.50,'2026-02-14','2026-07-21'),
('HT20260017','YG100017','徐国平','GZ-ZY','贵州遵义','仁怀市','K326',158.90,19760.00,'B2F',30.80,'2026-02-21','2026-07-24'),
('HT20260018','YG100018','何秀英','HN-CS','湖南长沙','长沙县','湘烟7号',124.70,15720.00,'C2F',27.60,'2026-02-27','2026-07-27'),
('HT20260019','YG100019','罗永生','SD-WF','山东潍坊','青州市','中烟100',139.20,17380.00,'C1F',28.70,'2026-03-03','2026-08-04'),
('HT20260020','YG100020','梁美玲','FJ-NP','福建南平','邵武市','翠碧1号',112.80,13840.00,'C2F',26.40,'2026-03-04','2026-08-05');

CREATE TABLE ods_yly_purchase_contract (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键',
  contract_no VARCHAR(32) NOT NULL COMMENT '合同号',
  sign_date DATE COMMENT '签订日期',
  region_code VARCHAR(16) COMMENT '产区编码',
  plan_quantity_kg DECIMAL(14,2) COMMENT '计划收购量(公斤)',
  actual_quantity_kg DECIMAL(14,2) COMMENT '实际收购量(公斤)',
  total_amount DECIMAL(16,2) COMMENT '收购金额(元)',
  contract_status VARCHAR(16) COMMENT '合同状态',
  create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='烟叶收购合同';

INSERT INTO ods_yly_purchase_contract
(contract_no,sign_date,region_code,plan_quantity_kg,actual_quantity_kg,total_amount,contract_status) VALUES
('HT20260001','2026-01-20','YN-KM',15000.00,15620.00,446733.20,'已完成'),
('HT20260002','2026-01-21','YN-KM',12000.00,12480.50,329485.20,'已完成'),
('HT20260003','2026-01-18','YN-YX',19000.00,19250.00,617925.00,'已完成'),
('HT20260004','2026-01-19','YN-YX',17000.00,17120.00,510137.60,'已完成'),
('HT20260005','2026-01-15','YN-QJ',26000.00,26400.00,683760.00,'已完成'),
('HT20260006','2026-01-16','YN-QJ',23000.00,23180.00,563274.00,'已完成'),
('HT20260007','2026-01-25','GZ-ZY',21500.00,21850.00,666425.00,'已完成'),
('HT20260008','2026-01-26','GZ-ZY',18000.00,17920.00,517888.00,'已完成'),
('HT20260009','2026-01-28','HN-CS',15000.00,14980.00,407456.00,'已完成'),
('HT20260010','2026-01-29','HN-CS',16800.00,16840.00,489844.00,'已完成'),
('HT20260011','2026-02-02','SD-WF',20000.00,20150.00,632710.00,'已完成'),
('HT20260012','2026-02-03','SD-WF',18200.00,18220.00,515626.00,'已完成'),
('HT20260013','2026-02-04','FJ-NP',13300.00,13260.00,355368.00,'已完成'),
('HT20260014','2026-02-05','FJ-NP',12000.00,11940.00,299694.00,'已完成'),
('HT20260015','2026-01-19','YN-YX',22500.00,22680.00,753576.00,'已完成'),
('HT20260016','2026-01-22','YN-KM',25800.00,25940.00,765230.00,'已完成'),
('HT20260017','2026-01-24','GZ-ZY',19700.00,19760.00,608728.00,'已完成'),
('HT20260018','2026-01-30','HN-CS',15700.00,15720.00,433872.00,'已完成'),
('HT20260019','2026-02-06','SD-WF',17400.00,17380.00,498806.00,'已完成'),
('HT20260020','2026-02-07','FJ-NP',13800.00,13840.00,365376.00,'已完成');

-- ============================================================
-- 2. ODS 原始层：卷烟生产
-- ============================================================
CREATE TABLE ods_prod_batch (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '批次ID',
  batch_no VARCHAR(32) NOT NULL COMMENT '生产批次号',
  factory_code VARCHAR(16) COMMENT '卷烟厂编码',
  factory_name VARCHAR(64) COMMENT '卷烟厂名称',
  brand_code VARCHAR(16) COMMENT '品牌编码',
  brand_name VARCHAR(64) COMMENT '品牌名称',
  product_code VARCHAR(16) COMMENT '规格编码',
  product_name VARCHAR(64) COMMENT '规格名称',
  produce_date DATE COMMENT '生产日期',
  plan_qty_box INT COMMENT '计划产量(箱)',
  actual_qty_box INT COMMENT '实际产量(箱)',
  qualified_qty_box INT COMMENT '合格产量(箱)',
  shift_name VARCHAR(16) COMMENT '班次',
  create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='卷烟生产批次原始记录';

INSERT INTO ods_prod_batch
(batch_no,factory_code,factory_name,brand_code,brand_name,product_code,product_name,produce_date,plan_qty_box,actual_qty_box,qualified_qty_box,shift_name) VALUES
('PC20260115001','FAC-YX','玉溪卷烟厂','BR-YX','玉溪','PRD-YX-001','玉溪(软)',  '2026-01-15',5200,5180,5162,'早班'),
('PC20260115002','FAC-YX','玉溪卷烟厂','BR-YX','玉溪','PRD-YX-002','玉溪(硬)',  '2026-01-15',4600,4590,4578,'中班'),
('PC20260116001','FAC-YX','玉溪卷烟厂','BR-HTS','红塔山','PRD-HTS-001','红塔山(经典)',  '2026-01-16',6100,6080,6052,'早班'),
('PC20260116002','FAC-YX','玉溪卷烟厂','BR-HTS','红塔山','PRD-HTS-002','红塔山(软)',  '2026-01-16',5800,5790,5766,'中班'),
('PC20260117001','FAC-KM','昆明卷烟厂','BR-YX','玉溪','PRD-YX-003','玉溪(和谐)',  '2026-01-17',4200,4190,4172,'早班'),
('PC20260117002','FAC-KM','昆明卷烟厂','BR-YX','玉溪','PRD-YX-001','玉溪(软)',  '2026-01-17',4800,4780,4752,'中班'),
('PC20260118001','FAC-KM','昆明卷烟厂','BR-YH','云烟','PRD-YH-001','云烟(紫)',  '2026-01-18',7500,7480,7442,'早班'),
('PC20260118002','FAC-KM','昆明卷烟厂','BR-YH','云烟','PRD-YH-002','云烟(珍品)',  '2026-01-18',6300,6290,6258,'中班'),
('PC20260119001','FAC-KM','昆明卷烟厂','BR-YH','云烟','PRD-YH-003','云烟(印象)',  '2026-01-19',3900,3880,3862,'早班'),
('PC20260119002','FAC-QJ','曲靖卷烟厂','BR-HTS','红塔山','PRD-HTS-001','红塔山(经典)',  '2026-01-19',5400,5390,5366,'中班'),
('PC20260120001','FAC-QJ','曲靖卷烟厂','BR-HTS','红塔山','PRD-HTS-003','红塔山(新时代)',  '2026-01-20',4700,4680,4652,'早班'),
('PC20260120002','FAC-QJ','曲靖卷烟厂','BR-YH','云烟','PRD-YH-001','云烟(紫)',  '2026-01-20',5100,5090,5066,'中班'),
('PC20260121001','FAC-DL','大理卷烟厂','BR-DL','大重九','PRD-DL-001','大重九(软)',  '2026-01-21',2600,2590,2584,'早班'),
('PC20260121002','FAC-DL','大理卷烟厂','BR-DL','大重九','PRD-DL-002','大重九(硬)',  '2026-01-21',2400,2390,2382,'中班'),
('PC20260122001','FAC-ZY','遵义卷烟厂','BR-HY','黄果树','PRD-HY-001','黄果树(精品)',  '2026-01-22',4900,4880,4856,'早班'),
('PC20260122002','FAC-ZY','遵义卷烟厂','BR-HY','黄果树','PRD-HY-002','黄果树(软)',  '2026-01-22',4300,4290,4262,'中班'),
('PC20260123001','FAC-CS','长沙卷烟厂','BR-FR','芙蓉王','PRD-FR-001','芙蓉王(硬)',  '2026-01-23',6800,6780,6752,'早班'),
('PC20260123002','FAC-CS','长沙卷烟厂','BR-FR','芙蓉王','PRD-FR-002','芙蓉王(蓝软)',  '2026-01-23',5900,5890,5862,'中班'),
('PC20260124001','FAC-CS','长沙卷烟厂','BR-BS','白沙','PRD-BS-001','白沙(精品)',  '2026-01-24',5500,5480,5452,'早班'),
('PC20260124002','FAC-CS','长沙卷烟厂','BR-BS','白沙','PRD-BS-002','白沙(软)',  '2026-01-24',5200,5190,5166,'中班'),
('PC20260125001','FAC-WF','潍坊卷烟厂','BR-TS','泰山','PRD-TS-001','泰山(望岳)',  '2026-01-25',3600,3590,3582,'早班'),
('PC20260125002','FAC-WF','潍坊卷烟厂','BR-TS','泰山','PRD-TS-002','泰山(将军)',  '2026-01-25',3300,3290,3278,'中班'),
('PC20260126001','FAC-NP','南平卷烟厂','BR-QY','七匹狼','PRD-QY-001','七匹狼(纯雅)',  '2026-01-26',2800,2790,2782,'早班'),
('PC20260126002','FAC-NP','南平卷烟厂','BR-QY','七匹狼','PRD-QY-002','七匹狼(软红)',  '2026-01-26',2600,2590,2582,'中班');

CREATE TABLE ods_prod_equipment_status (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键',
  equipment_code VARCHAR(32) NOT NULL COMMENT '设备编码',
  equipment_name VARCHAR(64) COMMENT '设备名称',
  factory_code VARCHAR(16) COMMENT '卷烟厂编码',
  run_status VARCHAR(16) COMMENT '运行状态',
  run_hours DECIMAL(8,2) COMMENT '运行时长(小时)',
  downtime_minutes INT COMMENT '停机时长(分钟)',
  oee_rate DECIMAL(6,2) COMMENT '设备综合效率(%)',
  stat_date DATE COMMENT '统计日期',
  create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='卷接包设备运行状态';

INSERT INTO ods_prod_equipment_status
(equipment_code,equipment_name,factory_code,run_status,run_hours,downtime_minutes,oee_rate,stat_date) VALUES
('EQ-YX-ZJ01','卷接机组01','FAC-YX','运行',20.50,30,92.40,'2026-01-15'),
('EQ-YX-ZJ02','卷接机组02','FAC-YX','运行',19.80,72,88.60,'2026-01-15'),
('EQ-YX-BZ01','包装机组01','FAC-YX','维护',12.30,465,64.20,'2026-01-15'),
('EQ-KM-ZJ01','卷接机组01','FAC-KM','运行',21.20,18,94.10,'2026-01-17'),
('EQ-KM-BZ01','包装机组01','FAC-KM','运行',20.90,24,93.20,'2026-01-17'),
('EQ-KM-BZ02','包装机组02','FAC-KM','停机',0.00,1440,0.00,'2026-01-17'),
('EQ-QJ-ZJ01','卷接机组01','FAC-QJ','运行',20.10,42,90.80,'2026-01-19'),
('EQ-DL-ZJ01','卷接机组01','FAC-DL','运行',18.60,96,85.30,'2026-01-21'),
('EQ-CS-ZJ01','卷接机组01','FAC-CS','运行',21.50,12,95.60,'2026-01-23'),
('EQ-CS-BZ01','包装机组01','FAC-CS','运行',21.30,20,94.80,'2026-01-23'),
('EQ-WF-ZJ01','卷接机组01','FAC-WF','维护',10.20,580,58.40,'2026-01-25'),
('EQ-NP-ZJ01','卷接机组01','FAC-NP','运行',19.40,60,89.20,'2026-01-26');

-- ============================================================
-- 3. ODS 原始层：质量管理
-- ============================================================
CREATE TABLE ods_qc_inspection (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '检验ID',
  inspection_no VARCHAR(32) NOT NULL COMMENT '检验单号',
  batch_no VARCHAR(32) COMMENT '生产批次号',
  inspection_type VARCHAR(32) COMMENT '检验类型',
  brand_name VARCHAR(64) COMMENT '品牌名称',
  sample_qty INT COMMENT '抽样数量',
  defect_qty INT COMMENT '不合格数量',
  pass_rate DECIMAL(6,2) COMMENT '合格率(%)',
  tar_content DECIMAL(6,2) COMMENT '焦油含量(mg)',
  nicotine_content DECIMAL(6,2) COMMENT '烟碱含量(mg)',
  co_content DECIMAL(6,2) COMMENT '一氧化碳(mg)',
  inspector VARCHAR(32) COMMENT '检验员',
  inspection_time DATETIME COMMENT '检验时间',
  result VARCHAR(16) COMMENT '检验结论'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='卷烟质量检验记录';

INSERT INTO ods_qc_inspection
(inspection_no,batch_no,inspection_type,brand_name,sample_qty,defect_qty,pass_rate,tar_content,nicotine_content,co_content,inspector,inspection_time,result) VALUES
('QC20260115001','PC20260115001','外观检验','玉溪',200,3,98.50,8.50,0.80,9.20,'李质检','2026-01-15 10:30:00','合格'),
('QC20260115002','PC20260115001','烟气分析','玉溪',50,1,98.00,8.40,0.78,9.10,'王检验','2026-01-15 14:20:00','合格'),
('QC20260115003','PC20260115002','外观检验','玉溪',200,5,97.50,8.60,0.82,9.30,'李质检','2026-01-15 16:40:00','合格'),
('QC20260116001','PC20260116001','外观检验','红塔山',200,2,99.00,10.20,0.90,11.50,'李质检','2026-01-16 10:15:00','合格'),
('QC20260116002','PC20260116002','物理指标','红塔山',100,8,92.00,10.30,0.92,11.60,'张检验','2026-01-16 15:30:00','不合格'),
('QC20260117001','PC20260117001','外观检验','玉溪',200,4,98.00,8.30,0.79,9.00,'王检验','2026-01-17 11:00:00','合格'),
('QC20260118001','PC20260118001','烟气分析','云烟',50,0,100.00,11.00,0.95,12.20,'李质检','2026-01-18 09:40:00','合格'),
('QC20260118002','PC20260118002','外观检验','云烟',200,6,97.00,11.20,0.96,12.40,'张检验','2026-01-18 14:10:00','合格'),
('QC20260119001','PC20260119001','外观检验','云烟',200,9,95.50,11.50,0.98,12.60,'王检验','2026-01-19 10:20:00','不合格'),
('QC20260120001','PC20260120001','物理指标','红塔山',100,3,97.00,10.40,0.91,11.70,'李质检','2026-01-20 11:30:00','合格'),
('QC20260121001','PC20260121001','外观检验','大重九',200,1,99.50,8.00,0.70,8.80,'张检验','2026-01-21 09:50:00','合格'),
('QC20260122001','PC20260122001','外观检验','黄果树',200,7,96.50,11.80,1.00,13.00,'王检验','2026-01-22 10:40:00','合格'),
('QC20260123001','PC20260123001','烟气分析','芙蓉王',50,0,100.00,10.00,0.88,11.00,'李质检','2026-01-23 09:30:00','合格'),
('QC20260123002','PC20260123002','外观检验','芙蓉王',200,3,98.50,10.10,0.89,11.10,'张检验','2026-01-23 15:20:00','合格'),
('QC20260124001','PC20260124001','外观检验','白沙',200,5,97.50,11.60,0.97,12.80,'王检验','2026-01-24 10:10:00','合格'),
('QC20260125001','PC20260125001','物理指标','泰山',100,12,88.00,12.00,1.05,13.50,'李质检','2026-01-25 11:40:00','不合格'),
('QC20260126001','PC20260126001','外观检验','七匹狼',200,4,98.00,11.40,0.94,12.50,'张检验','2026-01-26 10:00:00','合格');

CREATE TABLE ods_qc_nonconformance (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键',
  nc_no VARCHAR(32) NOT NULL COMMENT '不合格单号',
  batch_no VARCHAR(32) COMMENT '生产批次号',
  defect_type VARCHAR(32) COMMENT '缺陷类型',
  defect_desc VARCHAR(255) COMMENT '缺陷描述',
  severity VARCHAR(16) COMMENT '严重程度',
  handle_status VARCHAR(16) COMMENT '处理状态',
  handle_measure VARCHAR(255) COMMENT '处理措施',
  occur_time DATETIME COMMENT '发生时间',
  close_time DATETIME COMMENT '关闭时间'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='不合格品处理记录';

INSERT INTO ods_qc_nonconformance
(nc_no,batch_no,defect_type,defect_desc,severity,handle_status,handle_measure,occur_time,close_time) VALUES
('NC20260116001','PC20260116002','物理指标','烟支圆周偏差超出标准范围','一般','已关闭','调整成型机参数并复检','2026-01-16 15:40:00','2026-01-17 09:00:00'),
('NC20260119001','PC20260119001','外观缺陷','烟支表面有油渍','一般','已关闭','更换包装材料批次','2026-01-19 10:30:00','2026-01-20 08:30:00'),
('NC20260125001','PC20260125001','物理指标','烟支重量标偏超限','严重','处理中','停机检修重量控制系统','2026-01-25 09:20:00',NULL),
('NC20260125002','PC20260125001','外观缺陷','小盒包装封口不严','一般','已关闭','调整封口温度','2026-01-25 12:00:00','2026-01-25 18:00:00'),
('NC20260126001','PC20260126001','烟气指标','焦油含量接近上限','轻微','已关闭','加强烟丝配方管控','2026-01-26 11:00:00','2026-01-27 10:00:00');

-- ============================================================
-- 4. ODS 原始层：销售营销
-- ============================================================
CREATE TABLE ods_sale_dealer (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键',
  dealer_code VARCHAR(32) NOT NULL COMMENT '经销商编码',
  dealer_name VARCHAR(128) COMMENT '经销商名称',
  dealer_type VARCHAR(32) COMMENT '经销商类型',
  province VARCHAR(32) COMMENT '省份',
  city VARCHAR(32) COMMENT '城市',
  credit_level VARCHAR(8) COMMENT '信用等级',
  cooperate_date DATE COMMENT '合作开始日期',
  status VARCHAR(16) COMMENT '状态'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='卷烟经销商档案';

INSERT INTO ods_sale_dealer
(dealer_code,dealer_name,dealer_type,province,city,credit_level,cooperate_date,status) VALUES
('DL-YN-001','云南中烟销售有限公司','省级经销','云南','昆明','AAA','2018-03-01','正常'),
('DL-YN-002','昆明市烟草专卖局(公司)','地市经销','云南','昆明','AAA','2018-03-15','正常'),
('DL-YN-003','玉溪市烟草专卖局(公司)','地市经销','云南','玉溪','AAA','2018-04-01','正常'),
('DL-YN-004','曲靖市烟草专卖局(公司)','地市经销','云南','曲靖','AA','2018-04-10','正常'),
('DL-GZ-001','贵州省烟草专卖局(公司)','省级经销','贵州','贵阳','AAA','2019-01-05','正常'),
('DL-GZ-002','遵义市烟草专卖局(公司)','地市经销','贵州','遵义','AA','2019-02-01','正常'),
('DL-HN-001','湖南省烟草专卖局(公司)','省级经销','湖南','长沙','AAA','2019-05-20','正常'),
('DL-HN-002','长沙市烟草专卖局(公司)','地市经销','湖南','长沙','AAA','2019-06-01','正常'),
('DL-SD-001','山东省烟草专卖局(公司)','省级经销','山东','济南','AA','2020-01-10','正常'),
('DL-SD-002','潍坊市烟草专卖局(公司)','地市经销','山东','潍坊','A','2020-02-01','正常'),
('DL-FJ-001','福建省烟草专卖局(公司)','省级经销','福建','福州','AA','2020-03-15','正常'),
('DL-FJ-002','南平市烟草专卖局(公司)','地市经销','福建','南平','A','2020-04-01','正常'),
('DL-GD-001','广东省烟草专卖局(公司)','省级经销','广东','广州','AAA','2021-01-08','正常'),
('DL-GD-002','深圳市烟草专卖局(公司)','地市经销','广东','深圳','AAA','2021-02-01','正常'),
('DL-ZJ-001','浙江省烟草专卖局(公司)','省级经销','浙江','杭州','AA','2021-06-12','正常'),
('DL-JS-001','江苏省烟草专卖局(公司)','省级经销','江苏','南京','AA','2021-09-01','正常'),
('DL-SC-001','四川省烟草专卖局(公司)','省级经销','四川','成都','A','2022-03-20','正常'),
('DL-HB-001','湖北省烟草专卖局(公司)','省级经销','湖北','武汉','A','2022-07-15','暂停合作');

CREATE TABLE ods_sale_order (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '订单ID',
  order_no VARCHAR(32) NOT NULL COMMENT '订单号',
  order_date DATE COMMENT '订单日期',
  dealer_code VARCHAR(32) COMMENT '经销商编码',
  dealer_name VARCHAR(128) COMMENT '经销商名称',
  province VARCHAR(32) COMMENT '省份',
  brand_name VARCHAR(64) COMMENT '品牌名称',
  product_name VARCHAR(64) COMMENT '规格名称',
  order_qty_box INT COMMENT '订单数量(箱)',
  unit_price DECIMAL(12,2) COMMENT '单价(元/条)',
  order_amount DECIMAL(16,2) COMMENT '订单金额(元)',
  delivered_qty_box INT COMMENT '已发货数量(箱)',
  order_status VARCHAR(16) COMMENT '订单状态',
  create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='卷烟销售订单原始记录';

INSERT INTO ods_sale_order
(order_no,order_date,dealer_code,dealer_name,province,brand_name,product_name,order_qty_box,unit_price,order_amount,delivered_qty_box,order_status) VALUES
('SO20260201001','2026-02-01','DL-YN-001','云南中烟销售有限公司','云南','玉溪','玉溪(软)',500,230.00,5750000.00,500,'已完成'),
('SO20260201002','2026-02-01','DL-YN-002','昆明市烟草专卖局(公司)','云南','云烟','云烟(紫)',800,180.00,7200000.00,800,'已完成'),
('SO20260202001','2026-02-02','DL-YN-003','玉溪市烟草专卖局(公司)','云南','玉溪','玉溪(硬)',600,210.00,6300000.00,600,'已完成'),
('SO20260202002','2026-02-02','DL-YN-004','曲靖市烟草专卖局(公司)','云南','红塔山','红塔山(经典)',700,120.00,4200000.00,700,'已完成'),
('SO20260203001','2026-02-03','DL-GZ-001','贵州省烟草专卖局(公司)','贵州','黄果树','黄果树(精品)',650,110.00,3575000.00,650,'已完成'),
('SO20260203002','2026-02-03','DL-GZ-002','遵义市烟草专卖局(公司)','贵州','红塔山','红塔山(软)',450,100.00,2250000.00,450,'已完成'),
('SO20260204001','2026-02-04','DL-HN-001','湖南省烟草专卖局(公司)','湖南','芙蓉王','芙蓉王(硬)',900,250.00,11250000.00,900,'已完成'),
('SO20260204002','2026-02-04','DL-HN-002','长沙市烟草专卖局(公司)','湖南','白沙','白沙(精品)',750,90.00,3375000.00,750,'已完成'),
('SO20260205001','2026-02-05','DL-SD-001','山东省烟草专卖局(公司)','山东','泰山','泰山(望岳)',520,160.00,4160000.00,520,'已完成'),
('SO20260205002','2026-02-05','DL-SD-002','潍坊市烟草专卖局(公司)','山东','泰山','泰山(将军)',380,140.00,2660000.00,380,'已完成'),
('SO20260206001','2026-02-06','DL-FJ-001','福建省烟草专卖局(公司)','福建','七匹狼','七匹狼(纯雅)',420,150.00,3150000.00,420,'已完成'),
('SO20260206002','2026-02-06','DL-FJ-002','南平市烟草专卖局(公司)','福建','七匹狼','七匹狼(软红)',360,130.00,2340000.00,360,'已完成'),
('SO20260207001','2026-02-07','DL-GD-001','广东省烟草专卖局(公司)','广东','芙蓉王','芙蓉王(蓝软)',980,280.00,13720000.00,980,'已完成'),
('SO20260207002','2026-02-07','DL-GD-002','深圳市烟草专卖局(公司)','广东','云烟','云烟(珍品)',860,260.00,11180000.00,860,'已完成'),
('SO20260208001','2026-02-08','DL-ZJ-001','浙江省烟草专卖局(公司)','浙江','玉溪','玉溪(和谐)',540,240.00,6480000.00,540,'已完成'),
('SO20260208002','2026-02-08','DL-JS-001','江苏省烟草专卖局(公司)','江苏','大重九','大重九(软)',300,550.00,8250000.00,300,'已完成'),
('SO20260209001','2026-02-09','DL-SC-001','四川省烟草专卖局(公司)','四川','云烟','云烟(印象)',460,300.00,6900000.00,460,'已完成'),
('SO20260209002','2026-02-09','DL-HB-001','湖北省烟草专卖局(公司)','湖北','白沙','白沙(软)',410,80.00,1640000.00,200,'部分发货'),
('SO20260210001','2026-02-10','DL-YN-001','云南中烟销售有限公司','云南','红塔山','红塔山(新时代)',620,130.00,4030000.00,0,'待发货'),
('SO20260210002','2026-02-10','DL-HN-001','湖南省烟草专卖局(公司)','湖南','芙蓉王','芙蓉王(硬)',880,250.00,11000000.00,0,'待发货');

-- ============================================================
-- 5. ODS 原始层：仓储物流
-- ============================================================
CREATE TABLE ods_wms_inventory (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键',
  warehouse_code VARCHAR(32) COMMENT '仓库编码',
  warehouse_name VARCHAR(64) COMMENT '仓库名称',
  material_code VARCHAR(32) COMMENT '物料编码',
  material_name VARCHAR(128) COMMENT '物料名称',
  material_type VARCHAR(32) COMMENT '物料类型',
  batch_no VARCHAR(32) COMMENT '批次号',
  stock_qty DECIMAL(14,2) COMMENT '库存数量',
  unit VARCHAR(16) COMMENT '单位',
  safety_stock DECIMAL(14,2) COMMENT '安全库存',
  stock_amount DECIMAL(16,2) COMMENT '库存金额(元)',
  last_in_date DATE COMMENT '最近入库日期',
  stat_date DATE COMMENT '统计日期'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='原辅材料与成品库存';

INSERT INTO ods_wms_inventory
(warehouse_code,warehouse_name,material_code,material_name,material_type,batch_no,stock_qty,unit,safety_stock,stock_amount,last_in_date,stat_date) VALUES
('WH-YX-01','玉溪原料库','MAT-YL-001','云南C1F烟叶','烟叶','YL2026001',15620.00,'公斤',12000.00,446733.20,'2026-07-20','2026-08-01'),
('WH-YX-01','玉溪原料库','MAT-YL-002','云南C2F烟叶','烟叶','YL2026002',12480.50,'公斤',10000.00,329485.20,'2026-07-22','2026-08-01'),
('WH-YX-02','玉溪辅料库','MAT-FL-001','卷烟纸(32g)','辅料','FL2026015',8500.00,'公斤',6000.00,212500.00,'2026-01-14','2026-08-01'),
('WH-YX-02','玉溪辅料库','MAT-FL-002','醋纤滤棒','辅料','FL2026016',42000.00,'支',30000.00,378000.00,'2026-01-14','2026-08-01'),
('WH-YX-03','玉溪成品库','MAT-CP-001','玉溪(软)成品','成品','PC20260115001',5180.00,'箱',2000.00,11894000.00,'2026-01-15','2026-08-01'),
('WH-KM-01','昆明原料库','MAT-YL-003','云南B1F烟叶','烟叶','YL2026003',19250.00,'公斤',15000.00,617925.00,'2026-07-18','2026-08-01'),
('WH-KM-03','昆明成品库','MAT-CP-002','云烟(紫)成品','成品','PC20260118001',7480.00,'箱',3000.00,13464000.00,'2026-01-18','2026-08-01'),
('WH-CS-03','长沙成品库','MAT-CP-003','芙蓉王(硬)成品','成品','PC20260123001',6780.00,'箱',2500.00,16950000.00,'2026-01-23','2026-08-01'),
('WH-GZ-01','遵义原料库','MAT-YL-004','贵州B2F烟叶','烟叶','YL2026007',21850.00,'公斤',16000.00,666425.00,'2026-07-25','2026-08-01'),
('WH-SD-01','潍坊原料库','MAT-YL-005','山东B1F烟叶','烟叶','YL2026011',20150.00,'公斤',15000.00,632710.00,'2026-08-02','2026-08-01'),
('WH-FJ-01','南平原料库','MAT-YL-006','福建C2F烟叶','烟叶','YL2026013',13260.00,'公斤',11000.00,355368.00,'2026-07-30','2026-08-01'),
('WH-WF-02','潍坊辅料库','MAT-FL-003','成形纸','辅料','FL2026020',3200.00,'公斤',2500.00,96000.00,'2026-01-20','2026-08-01');

CREATE TABLE ods_wms_outbound (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键',
  outbound_no VARCHAR(32) COMMENT '出库单号',
  outbound_date DATE COMMENT '出库日期',
  warehouse_code VARCHAR(32) COMMENT '仓库编码',
  dealer_code VARCHAR(32) COMMENT '经销商编码',
  brand_name VARCHAR(64) COMMENT '品牌名称',
  outbound_qty_box INT COMMENT '出库数量(箱)',
  transport_type VARCHAR(16) COMMENT '运输方式',
  transport_company VARCHAR(64) COMMENT '承运单位',
  arrive_date DATE COMMENT '到达日期',
  outbound_status VARCHAR(16) COMMENT '出库状态'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='成品出库与发运记录';

INSERT INTO ods_wms_outbound
(outbound_no,outbound_date,warehouse_code,dealer_code,brand_name,outbound_qty_box,transport_type,transport_company,arrive_date,outbound_status) VALUES
('OB20260202001','2026-02-02','WH-YX-03','DL-YN-001','玉溪',500,'公路','云南烟草物流',  '2026-02-03','已到达'),
('OB20260202002','2026-02-02','WH-KM-03','DL-YN-002','云烟',800,'公路','云南烟草物流',  '2026-02-03','已到达'),
('OB20260203001','2026-02-03','WH-YX-03','DL-YN-003','玉溪',600,'公路','云南烟草物流',  '2026-02-04','已到达'),
('OB20260203002','2026-02-03','WH-KM-03','DL-YN-004','红塔山',700,'铁路','中铁快运',  '2026-02-05','已到达'),
('OB20260204001','2026-02-04','WH-GZ-01','DL-GZ-001','黄果树',650,'公路','贵州烟草物流',  '2026-02-05','已到达'),
('OB20260205001','2026-02-05','WH-CS-03','DL-HN-001','芙蓉王',900,'公路','湖南烟草物流',  '2026-02-06','已到达'),
('OB20260206001','2026-02-06','WH-CS-03','DL-HN-002','白沙',750,'公路','湖南烟草物流',  '2026-02-07','已到达'),
('OB20260207001','2026-02-07','WH-SD-01','DL-SD-001','泰山',520,'公路','山东烟草物流',  '2026-02-08','已到达'),
('OB20260208001','2026-02-08','WH-CS-03','DL-GD-001','芙蓉王',980,'铁路','中铁快运',  '2026-02-11','已到达'),
('OB20260209001','2026-02-09','WH-KM-03','DL-GD-002','云烟',860,'铁路','中铁快运',  '2026-02-12','已到达'),
('OB20260210001','2026-02-10','WH-YX-03','DL-ZJ-001','玉溪',540,'公路','云南烟草物流',  '2026-02-12','运输中'),
('OB20260211001','2026-02-11','WH-NP-01','DL-FJ-001','七匹狼',420,'公路','福建烟草物流',  NULL,'待发运');

-- ============================================================
-- 6. ODS 原始层：专卖管理
-- ============================================================
CREATE TABLE ods_mono_permit (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键',
  permit_no VARCHAR(32) COMMENT '许可证号',
  permit_type VARCHAR(32) COMMENT '许可类型',
  holder_name VARCHAR(128) COMMENT '持证主体',
  province VARCHAR(32) COMMENT '省份',
  city VARCHAR(32) COMMENT '城市',
  issue_date DATE COMMENT '发证日期',
  expire_date DATE COMMENT '到期日期',
  permit_status VARCHAR(16) COMMENT '许可状态'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='烟草专卖许可证';

INSERT INTO ods_mono_permit
(permit_no,permit_type,holder_name,province,city,issue_date,expire_date,permit_status) VALUES
('ZM-YN-2023-0001','烟草专卖生产企业许可证','云南中烟工业有限责任公司','云南','昆明','2023-01-01','2028-12-31','有效'),
('ZM-YN-2023-0002','烟草专卖批发企业许可证','云南省烟草公司','云南','昆明','2023-01-01','2028-12-31','有效'),
('ZM-YN-2023-0101','烟草专卖零售许可证','昆明百货大楼烟酒店','云南','昆明','2023-03-15','2027-03-14','有效'),
('ZM-YN-2023-0102','烟草专卖零售许可证','玉溪红塔区便民超市','云南','玉溪','2023-04-01','2027-03-31','有效'),
('ZM-GZ-2023-0001','烟草专卖生产企业许可证','贵州中烟工业有限责任公司','贵州','贵阳','2023-01-01','2028-12-31','有效'),
('ZM-HN-2023-0001','烟草专卖生产企业许可证','湖南中烟工业有限责任公司','湖南','长沙','2023-01-01','2028-12-31','有效'),
('ZM-SD-2023-0001','烟草专卖生产企业许可证','山东中烟工业有限责任公司','山东','济南','2023-01-01','2028-12-31','有效'),
('ZM-FJ-2023-0001','烟草专卖生产企业许可证','福建中烟工业有限责任公司','福建','厦门','2023-01-01','2028-12-31','有效'),
('ZM-GD-2023-0101','烟草专卖零售许可证','广州天河城烟酒专柜','广东','广州','2023-05-20','2027-05-19','有效'),
('ZM-ZJ-2022-0101','烟草专卖零售许可证','杭州西湖区烟酒商行','浙江','杭州','2022-06-10','2027-06-09','即将到期'),
('ZM-JS-2021-0101','烟草专卖零售许可证','南京鼓楼烟酒店','江苏','南京','2021-09-01','2026-08-31','已过期'),
('ZM-SC-2024-0101','烟草专卖零售许可证','成都春熙路烟酒城','四川','成都','2024-01-10','2028-01-09','有效');

CREATE TABLE ods_mono_case (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键',
  case_no VARCHAR(32) COMMENT '案件编号',
  case_type VARCHAR(32) COMMENT '案件类型',
  case_date DATE COMMENT '立案日期',
  province VARCHAR(32) COMMENT '省份',
  city VARCHAR(32) COMMENT '城市',
  involved_amount DECIMAL(16,2) COMMENT '涉案金额(元)',
  involved_qty_box INT COMMENT '涉案卷烟数量(箱)',
  case_status VARCHAR(16) COMMENT '案件状态',
  penalty_result VARCHAR(255) COMMENT '处理结果'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='专卖违法案件';

INSERT INTO ods_mono_case
(case_no,case_type,case_date,province,city,involved_amount,involved_qty_box,case_status,penalty_result) VALUES
('AJ2026001','无证经营',  '2026-01-08','云南','昆明',85600.00,42,'已结案','没收违法所得并处罚款'),
('AJ2026002','假冒卷烟',  '2026-01-15','云南','玉溪',256800.00,126,'已结案','移送公安机关'),
('AJ2026003','非法渠道进货','2026-01-22','贵州','遵义',42600.00,21,'已结案','罚款并警告'),
('AJ2026004','走私卷烟',  '2026-02-03','广东','深圳',685200.00,338,'侦查中',NULL),
('AJ2026005','无证经营',  '2026-02-11','湖南','长沙',32800.00,16,'已结案','没收违法所得'),
('AJ2026006','假冒卷烟',  '2026-02-18','福建','南平',143500.00,70,'侦查中',NULL);

-- ============================================================
-- 7. ODS 原始层：供应商与物料领用
-- ============================================================
CREATE TABLE ods_supplier_master (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键',
  supplier_code VARCHAR(32) COMMENT '供应商编码',
  supplier_name VARCHAR(128) COMMENT '供应商名称',
  supplier_type VARCHAR(32) COMMENT '供应商类型',
  province VARCHAR(32) COMMENT '省份',
  credit_rating VARCHAR(8) COMMENT '信用评级',
  annual_amount DECIMAL(16,2) COMMENT '年度采购额(元)',
  cooperate_status VARCHAR(16) COMMENT '合作状态'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='供应商主数据';

INSERT INTO ods_supplier_master
(supplier_code,supplier_name,supplier_type,province,credit_rating,annual_amount,cooperate_status) VALUES
('SUP-001','民丰特种纸股份有限公司','卷烟纸供应商','浙江','A',8600000.00,'合作中'),
('SUP-002','云南红塔蓝鹰纸业有限公司','卷烟纸供应商','云南','A',12400000.00,'合作中'),
('SUP-003','珠海醋酸纤维有限公司','滤棒供应商','广东','A',25800000.00,'合作中'),
('SUP-004','南通醋酸纤维有限公司','滤棒供应商','江苏','A',32600000.00,'合作中'),
('SUP-005','上海烟草机械有限责任公司','设备供应商','上海','A',15600000.00,'合作中'),
('SUP-006','昆明船舶设备集团有限公司','设备供应商','云南','B',6800000.00,'合作中'),
('SUP-007','云南白药集团医药电子商务有限公司','香精香料供应商','云南','B',3200000.00,'观察'),
('SUP-008','湖南中烟工业有限责任公司香精香料分公司','香精香料供应商','湖南','A',5600000.00,'合作中');

CREATE TABLE ods_material_issue (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键',
  issue_no VARCHAR(32) COMMENT '领料单号',
  issue_date DATE COMMENT '领料日期',
  factory_code VARCHAR(16) COMMENT '卷烟厂编码',
  batch_no VARCHAR(32) COMMENT '生产批次号',
  material_code VARCHAR(32) COMMENT '物料编码',
  material_name VARCHAR(128) COMMENT '物料名称',
  supplier_code VARCHAR(32) COMMENT '供应商编码',
  issue_qty DECIMAL(14,2) COMMENT '领用数量',
  unit VARCHAR(16) COMMENT '单位',
  issue_amount DECIMAL(16,2) COMMENT '领用金额(元)'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='原辅材料领用记录';

INSERT INTO ods_material_issue
(issue_no,issue_date,factory_code,batch_no,material_code,material_name,supplier_code,issue_qty,unit,issue_amount) VALUES
('MI20260115001','2026-01-15','FAC-YX','PC20260115001','MAT-YL-001','云南C1F烟叶','SUP-001',8600.00,'公斤',246000.00),
('MI20260115002','2026-01-15','FAC-YX','PC20260115001','MAT-FL-001','卷烟纸(32g)','SUP-001',1250.00,'公斤',31250.00),
('MI20260115003','2026-01-15','FAC-YX','PC20260115001','MAT-FL-002','醋纤滤棒','SUP-003',6180.00,'万支',55620.00),
('MI20260116001','2026-01-16','FAC-YX','PC20260116001','MAT-YL-002','云南C2F烟叶','SUP-002',9200.00,'公斤',238740.00),
('MI20260117001','2026-01-17','FAC-KM','PC20260117002','MAT-YL-001','云南C1F烟叶','SUP-001',7400.00,'公斤',211700.00),
('MI20260118001','2026-01-18','FAC-KM','PC20260118001','MAT-YL-003','云南B1F烟叶','SUP-002',11600.00,'公斤',372000.00),
('MI20260123001','2026-01-23','FAC-CS','PC20260123001','MAT-YL-004','湖南B2F烟叶','SUP-004',9800.00,'公斤',298000.00),
('MI20260123002','2026-01-23','FAC-CS','PC20260123001','MAT-FL-002','醋纤滤棒','SUP-004',8250.00,'万支',74250.00);

-- ============================================================
-- 8. DIM 维度层：品牌 / 产区 / 产品 / 经销商
-- ============================================================
CREATE TABLE dim_brand (
  brand_code VARCHAR(16) PRIMARY KEY COMMENT '品牌编码',
  brand_name VARCHAR(64) COMMENT '品牌名称',
  company_name VARCHAR(128) COMMENT '所属中烟公司',
  brand_level VARCHAR(16) COMMENT '品牌层级',
  price_band VARCHAR(16) COMMENT '价位段',
  launch_year INT COMMENT '上市年份'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='品牌维度';

INSERT INTO dim_brand (brand_code,brand_name,company_name,brand_level,price_band,launch_year) VALUES
('BR-YX','玉溪','云南中烟工业有限责任公司','高端','高端',1973),
('BR-YH','云烟','云南中烟工业有限责任公司','高端','中高端',1958),
('BR-HTS','红塔山','云南中烟工业有限责任公司','主力','中端',1959),
('BR-DL','大重九','云南中烟工业有限责任公司','超高端','超高端',1922),
('BR-HY','黄果树','贵州中烟工业有限责任公司','主力','中端',1992),
('BR-FR','芙蓉王','湖南中烟工业有限责任公司','高端','高端',1994),
('BR-BS','白沙','湖南中烟工业有限责任公司','主力','中低端',1975),
('BR-TS','泰山','山东中烟工业有限责任公司','主力','中端',1928),
('BR-QY','七匹狼','福建中烟工业有限责任公司','主力','中端',1995);

CREATE TABLE dim_region (
  region_code VARCHAR(16) PRIMARY KEY COMMENT '产区编码',
  region_name VARCHAR(64) COMMENT '产区名称',
  province VARCHAR(32) COMMENT '省份',
  big_region VARCHAR(16) COMMENT '大区',
  climate_zone VARCHAR(32) COMMENT '气候带',
  is_core_region VARCHAR(4) COMMENT '是否核心产区'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='产区维度';

INSERT INTO dim_region (region_code,region_name,province,big_region,climate_zone,is_core_region) VALUES
('YN-KM','云南昆明','云南','西南','亚热带高原季风','是'),
('YN-YX','云南玉溪','云南','西南','亚热带高原季风','是'),
('YN-QJ','云南曲靖','云南','西南','亚热带高原季风','是'),
('GZ-ZY','贵州遵义','贵州','西南','亚热带季风','是'),
('HN-CS','湖南长沙','湖南','华中','亚热带季风','否'),
('SD-WF','山东潍坊','山东','华东','暖温带季风','否'),
('FJ-NP','福建南平','福建','华东','亚热带季风','否');

CREATE TABLE dim_product (
  product_code VARCHAR(16) PRIMARY KEY COMMENT '规格编码',
  product_name VARCHAR(64) COMMENT '规格名称',
  brand_code VARCHAR(16) COMMENT '品牌编码',
  pack_type VARCHAR(16) COMMENT '包装形式',
  tar_level VARCHAR(16) COMMENT '焦油量档次',
  retail_price DECIMAL(10,2) COMMENT '建议零售价(元/条)',
  status VARCHAR(16) COMMENT '状态'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='产品规格维度';

INSERT INTO dim_product (product_code,product_name,brand_code,pack_type,tar_level,retail_price,status) VALUES
('PRD-YX-001','玉溪(软)','BR-YX','软包','中',230.00,'在产'),
('PRD-YX-002','玉溪(硬)','BR-YX','硬包','中',210.00,'在产'),
('PRD-YX-003','玉溪(和谐)','BR-YX','硬包','低',240.00,'在产'),
('PRD-YH-001','云烟(紫)','BR-YH','软包','中',180.00,'在产'),
('PRD-YH-002','云烟(珍品)','BR-YH','硬包','中',260.00,'在产'),
('PRD-YH-003','云烟(印象)','BR-YH','硬包','低',300.00,'在产'),
('PRD-HTS-001','红塔山(经典)','BR-HTS','软包','中',120.00,'在产'),
('PRD-HTS-002','红塔山(软)','BR-HTS','软包','中',100.00,'在产'),
('PRD-HTS-003','红塔山(新时代)','BR-HTS','硬包','中',130.00,'在产'),
('PRD-DL-001','大重九(软)','BR-DL','软包','中',550.00,'在产'),
('PRD-DL-002','大重九(硬)','BR-DL','硬包','中',600.00,'在产'),
('PRD-HY-001','黄果树(精品)','BR-HY','软包','中',110.00,'在产'),
('PRD-HY-002','黄果树(软)','BR-HY','软包','中',95.00,'在产'),
('PRD-FR-001','芙蓉王(硬)','BR-FR','硬包','中',250.00,'在产'),
('PRD-FR-002','芙蓉王(蓝软)','BR-FR','软包','中',280.00,'在产'),
('PRD-BS-001','白沙(精品)','BR-BS','软包','中',90.00,'在产'),
('PRD-BS-002','白沙(软)','BR-BS','软包','中',80.00,'在产'),
('PRD-TS-001','泰山(望岳)','BR-TS','硬包','中',160.00,'在产'),
('PRD-TS-002','泰山(将军)','BR-TS','硬包','中',140.00,'在产'),
('PRD-QY-001','七匹狼(纯雅)','BR-QY','硬包','低',150.00,'在产'),
('PRD-QY-002','七匹狼(软红)','BR-QY','软包','中',130.00,'在产');

CREATE TABLE dim_dealer (
  dealer_code VARCHAR(32) PRIMARY KEY COMMENT '经销商编码',
  dealer_name VARCHAR(128) COMMENT '经销商名称',
  dealer_type VARCHAR(32) COMMENT '经销商类型',
  province VARCHAR(32) COMMENT '省份',
  big_region VARCHAR(16) COMMENT '大区',
  channel_type VARCHAR(32) COMMENT '渠道类型',
  credit_level VARCHAR(8) COMMENT '信用等级'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='经销商维度';

INSERT INTO dim_dealer (dealer_code,dealer_name,dealer_type,province,big_region,channel_type,credit_level) VALUES
('DL-YN-001','云南中烟销售有限公司','省级经销','云南','西南','省级批发','AAA'),
('DL-YN-002','昆明市烟草专卖局(公司)','地市经销','云南','西南','地市批发','AAA'),
('DL-YN-003','玉溪市烟草专卖局(公司)','地市经销','云南','西南','地市批发','AAA'),
('DL-YN-004','曲靖市烟草专卖局(公司)','地市经销','云南','西南','地市批发','AA'),
('DL-GZ-001','贵州省烟草专卖局(公司)','省级经销','贵州','西南','省级批发','AAA'),
('DL-GZ-002','遵义市烟草专卖局(公司)','地市经销','贵州','西南','地市批发','AA'),
('DL-HN-001','湖南省烟草专卖局(公司)','省级经销','湖南','华中','省级批发','AAA'),
('DL-HN-002','长沙市烟草专卖局(公司)','地市经销','湖南','华中','地市批发','AAA'),
('DL-SD-001','山东省烟草专卖局(公司)','省级经销','山东','华东','省级批发','AA'),
('DL-SD-002','潍坊市烟草专卖局(公司)','地市经销','山东','华东','地市批发','A'),
('DL-FJ-001','福建省烟草专卖局(公司)','省级经销','福建','华东','省级批发','AA'),
('DL-FJ-002','南平市烟草专卖局(公司)','地市经销','福建','华东','地市批发','A'),
('DL-GD-001','广东省烟草专卖局(公司)','省级经销','广东','华南','省级批发','AAA'),
('DL-GD-002','深圳市烟草专卖局(公司)','地市经销','广东','华南','地市批发','AAA'),
('DL-ZJ-001','浙江省烟草专卖局(公司)','省级经销','浙江','华东','省级批发','AA'),
('DL-JS-001','江苏省烟草专卖局(公司)','省级经销','江苏','华东','省级批发','AA'),
('DL-SC-001','四川省烟草专卖局(公司)','省级经销','四川','西南','省级批发','A'),
('DL-HB-001','湖北省烟草专卖局(公司)','省级经销','湖北','华中','省级批发','A');

-- ============================================================
-- 9. DWD 明细层：由 ODS 清洗加工而来
-- ============================================================
CREATE TABLE dwd_yly_planting_detail (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  contract_no VARCHAR(32) COMMENT '合同号',
  farmer_name VARCHAR(64) COMMENT '烟农姓名',
  region_name VARCHAR(64) COMMENT '产区名称',
  province VARCHAR(32) COMMENT '省份',
  tobacco_variety VARCHAR(32) COMMENT '品种',
  planting_area_mu DECIMAL(12,2) COMMENT '种植面积(亩)',
  yield_kg DECIMAL(12,2) COMMENT '交售量(公斤)',
  grade_level VARCHAR(16) COMMENT '等级',
  unit_price DECIMAL(10,2) COMMENT '收购单价',
  total_amount DECIMAL(16,2) COMMENT '收购金额',
  yield_per_mu DECIMAL(10,2) COMMENT '亩产(公斤/亩)',
  etl_date DATE COMMENT 'ETL日期'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='烟叶种植收购明细';

INSERT INTO dwd_yly_planting_detail
(contract_no,farmer_name,region_name,province,tobacco_variety,planting_area_mu,yield_kg,grade_level,unit_price,total_amount,yield_per_mu,etl_date)
SELECT p.contract_no, p.farmer_name, p.region_name,
       SUBSTRING_INDEX(p.region_name,'-',1),
       p.tobacco_variety, p.planting_area_mu, p.yield_kg, p.grade_level, p.purchase_price,
       ROUND(p.yield_kg * p.purchase_price, 2),
       ROUND(p.yield_kg / p.planting_area_mu, 2),
       '2026-08-02'
FROM ods_yly_planting_record p;

CREATE TABLE dwd_prod_batch_detail (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  batch_no VARCHAR(32) COMMENT '批次号',
  factory_name VARCHAR(64) COMMENT '卷烟厂',
  brand_name VARCHAR(64) COMMENT '品牌',
  product_name VARCHAR(64) COMMENT '规格',
  produce_date DATE COMMENT '生产日期',
  plan_qty_box INT COMMENT '计划产量',
  actual_qty_box INT COMMENT '实际产量',
  qualified_qty_box INT COMMENT '合格产量',
  achieve_rate DECIMAL(6,2) COMMENT '计划达成率(%)',
  pass_rate DECIMAL(6,2) COMMENT '合格率(%)',
  etl_date DATE COMMENT 'ETL日期'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='卷烟生产批次明细';

INSERT INTO dwd_prod_batch_detail
(batch_no,factory_name,brand_name,product_name,produce_date,plan_qty_box,actual_qty_box,qualified_qty_box,achieve_rate,pass_rate,etl_date)
SELECT batch_no, factory_name, brand_name, product_name, produce_date, plan_qty_box, actual_qty_box, qualified_qty_box,
       ROUND(actual_qty_box / plan_qty_box * 100, 2),
       ROUND(qualified_qty_box / actual_qty_box * 100, 2),
       '2026-02-01'
FROM ods_prod_batch;

CREATE TABLE dwd_qc_inspection_detail (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  inspection_no VARCHAR(32) COMMENT '检验单号',
  batch_no VARCHAR(32) COMMENT '批次号',
  brand_name VARCHAR(64) COMMENT '品牌',
  inspection_type VARCHAR(32) COMMENT '检验类型',
  sample_qty INT COMMENT '抽样数',
  defect_qty INT COMMENT '不合格数',
  pass_rate DECIMAL(6,2) COMMENT '合格率(%)',
  tar_content DECIMAL(6,2) COMMENT '焦油量',
  nicotine_content DECIMAL(6,2) COMMENT '烟碱量',
  co_content DECIMAL(6,2) COMMENT '一氧化碳',
  result VARCHAR(16) COMMENT '结论',
  etl_date DATE COMMENT 'ETL日期'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='质量检验明细';

INSERT INTO dwd_qc_inspection_detail
(inspection_no,batch_no,brand_name,inspection_type,sample_qty,defect_qty,pass_rate,tar_content,nicotine_content,co_content,result,etl_date)
SELECT inspection_no, batch_no, brand_name, inspection_type, sample_qty, defect_qty, pass_rate,
       tar_content, nicotine_content, co_content, result, '2026-02-01'
FROM ods_qc_inspection;

CREATE TABLE dwd_sale_order_detail (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  order_no VARCHAR(32) COMMENT '订单号',
  order_date DATE COMMENT '订单日期',
  dealer_name VARCHAR(128) COMMENT '经销商',
  province VARCHAR(32) COMMENT '省份',
  brand_name VARCHAR(64) COMMENT '品牌',
  product_name VARCHAR(64) COMMENT '规格',
  order_qty_box INT COMMENT '订单数量(箱)',
  order_amount DECIMAL(16,2) COMMENT '订单金额',
  delivered_qty_box INT COMMENT '已发货数量',
  deliver_rate DECIMAL(6,2) COMMENT '发货完成率(%)',
  avg_price_per_box DECIMAL(12,2) COMMENT '单箱均价',
  order_status VARCHAR(16) COMMENT '订单状态',
  etl_date DATE COMMENT 'ETL日期'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='销售订单明细';

INSERT INTO dwd_sale_order_detail
(order_no,order_date,dealer_name,province,brand_name,product_name,order_qty_box,order_amount,delivered_qty_box,deliver_rate,avg_price_per_box,order_status,etl_date)
SELECT order_no, order_date, dealer_name, province, brand_name, product_name, order_qty_box, order_amount, delivered_qty_box,
       ROUND(delivered_qty_box / order_qty_box * 100, 2),
       ROUND(order_amount / order_qty_box, 2),
       order_status, '2026-02-11'
FROM ods_sale_order;

CREATE TABLE dwd_wms_stock_detail (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  warehouse_name VARCHAR(64) COMMENT '仓库',
  material_name VARCHAR(128) COMMENT '物料',
  material_type VARCHAR(32) COMMENT '物料类型',
  stock_qty DECIMAL(14,2) COMMENT '库存量',
  safety_stock DECIMAL(14,2) COMMENT '安全库存',
  stock_amount DECIMAL(16,2) COMMENT '库存金额',
  stock_ratio DECIMAL(10,2) COMMENT '库存水位比(%)',
  is_below_safety VARCHAR(4) COMMENT '是否低于安全库存',
  stat_date DATE COMMENT '统计日期',
  etl_date DATE COMMENT 'ETL日期'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='仓储库存明细';

INSERT INTO dwd_wms_stock_detail
(warehouse_name,material_name,material_type,stock_qty,safety_stock,stock_amount,stock_ratio,is_below_safety,stat_date,etl_date)
SELECT warehouse_name, material_name, material_type, stock_qty, safety_stock, stock_amount,
       ROUND(stock_qty / safety_stock * 100, 2),
       CASE WHEN stock_qty < safety_stock THEN '是' ELSE '否' END,
       stat_date, '2026-08-02'
FROM ods_wms_inventory;

-- ============================================================
-- 10. DWS 汇总层：按月按维度汇总
-- ============================================================
CREATE TABLE dws_yly_region_month (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  stat_month VARCHAR(8) COMMENT '统计月份',
  region_name VARCHAR(64) COMMENT '产区',
  province VARCHAR(32) COMMENT '省份',
  farmer_count INT COMMENT '烟农数',
  total_area_mu DECIMAL(14,2) COMMENT '总种植面积(亩)',
  total_yield_kg DECIMAL(16,2) COMMENT '总交售量(公斤)',
  avg_price DECIMAL(10,2) COMMENT '均价',
  total_amount DECIMAL(18,2) COMMENT '总金额',
  avg_yield_per_mu DECIMAL(10,2) COMMENT '平均亩产'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='烟叶产区月度汇总';

INSERT INTO dws_yly_region_month
(stat_month,region_name,province,farmer_count,total_area_mu,total_yield_kg,avg_price,total_amount,avg_yield_per_mu)
SELECT '2026-07', region_name, province, COUNT(*), SUM(planting_area_mu), SUM(yield_kg),
       ROUND(AVG(unit_price),2), SUM(total_amount), ROUND(SUM(yield_kg)/SUM(planting_area_mu),2)
FROM dwd_yly_planting_detail GROUP BY region_name, province;

CREATE TABLE dws_prod_brand_month (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  stat_month VARCHAR(8) COMMENT '统计月份',
  brand_name VARCHAR(64) COMMENT '品牌',
  batch_count INT COMMENT '批次数',
  total_plan_box INT COMMENT '计划总产量',
  total_actual_box INT COMMENT '实际总产量',
  total_qualified_box INT COMMENT '合格总产量',
  avg_achieve_rate DECIMAL(6,2) COMMENT '平均达成率',
  avg_pass_rate DECIMAL(6,2) COMMENT '平均合格率'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='品牌月度生产汇总';

INSERT INTO dws_prod_brand_month
(stat_month,brand_name,batch_count,total_plan_box,total_actual_box,total_qualified_box,avg_achieve_rate,avg_pass_rate)
SELECT '2026-01', brand_name, COUNT(*), SUM(plan_qty_box), SUM(actual_qty_box), SUM(qualified_qty_box),
       ROUND(AVG(achieve_rate),2), ROUND(AVG(pass_rate),2)
FROM dwd_prod_batch_detail GROUP BY brand_name;

CREATE TABLE dws_sale_channel_month (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  stat_month VARCHAR(8) COMMENT '统计月份',
  province VARCHAR(32) COMMENT '省份',
  brand_name VARCHAR(64) COMMENT '品牌',
  order_count INT COMMENT '订单数',
  total_qty_box INT COMMENT '总销量(箱)',
  total_amount DECIMAL(18,2) COMMENT '总销售额',
  avg_deliver_rate DECIMAL(6,2) COMMENT '平均发货率',
  avg_price_per_box DECIMAL(12,2) COMMENT '单箱均价'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='渠道月度销售汇总';

INSERT INTO dws_sale_channel_month
(stat_month,province,brand_name,order_count,total_qty_box,total_amount,avg_deliver_rate,avg_price_per_box)
SELECT '2026-02', province, brand_name, COUNT(*), SUM(order_qty_box), SUM(order_amount),
       ROUND(AVG(deliver_rate),2), ROUND(SUM(order_amount)/SUM(order_qty_box),2)
FROM dwd_sale_order_detail GROUP BY province, brand_name;

CREATE TABLE dws_qc_pass_rate_month (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  stat_month VARCHAR(8) COMMENT '统计月份',
  brand_name VARCHAR(64) COMMENT '品牌',
  inspection_type VARCHAR(32) COMMENT '检验类型',
  inspection_count INT COMMENT '检验次数',
  total_sample INT COMMENT '总抽样数',
  total_defect INT COMMENT '总不合格数',
  avg_pass_rate DECIMAL(6,2) COMMENT '平均合格率',
  avg_tar DECIMAL(6,2) COMMENT '平均焦油量'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='质量合格率月度汇总';

INSERT INTO dws_qc_pass_rate_month
(stat_month,brand_name,inspection_type,inspection_count,total_sample,total_defect,avg_pass_rate,avg_tar)
SELECT '2026-01', brand_name, inspection_type, COUNT(*), SUM(sample_qty), SUM(defect_qty),
       ROUND(AVG(pass_rate),2), ROUND(AVG(tar_content),2)
FROM dwd_qc_inspection_detail GROUP BY brand_name, inspection_type;

CREATE TABLE dws_wms_turnover_month (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  stat_month VARCHAR(8) COMMENT '统计月份',
  warehouse_name VARCHAR(64) COMMENT '仓库',
  material_type VARCHAR(32) COMMENT '物料类型',
  sku_count INT COMMENT '物料种类数',
  total_stock_amount DECIMAL(18,2) COMMENT '库存总金额',
  below_safety_count INT COMMENT '低于安全库存数',
  avg_stock_ratio DECIMAL(10,2) COMMENT '平均库存水位'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='仓储周转月度汇总';

INSERT INTO dws_wms_turnover_month
(stat_month,warehouse_name,material_type,sku_count,total_stock_amount,below_safety_count,avg_stock_ratio)
SELECT '2026-08', warehouse_name, material_type, COUNT(*), SUM(stock_amount),
       SUM(CASE WHEN is_below_safety='是' THEN 1 ELSE 0 END), ROUND(AVG(stock_ratio),2)
FROM dwd_wms_stock_detail GROUP BY warehouse_name, material_type;

-- ============================================================
-- 11. ADS 应用层：面向看板
-- ============================================================
CREATE TABLE ads_sale_dashboard (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  stat_month VARCHAR(8) COMMENT '统计月份',
  province VARCHAR(32) COMMENT '省份',
  total_qty_box INT COMMENT '销量(箱)',
  total_amount DECIMAL(18,2) COMMENT '销售额',
  brand_count INT COMMENT '品牌数',
  avg_price_per_box DECIMAL(12,2) COMMENT '单箱均价',
  rank_no INT COMMENT '销售额排名'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='销售看板数据集';

INSERT INTO ads_sale_dashboard
(stat_month,province,total_qty_box,total_amount,brand_count,avg_price_per_box,rank_no)
SELECT stat_month, province, SUM(total_qty_box), SUM(total_amount), COUNT(DISTINCT brand_name),
       ROUND(SUM(total_amount)/SUM(total_qty_box),2),
       ROW_NUMBER() OVER (ORDER BY SUM(total_amount) DESC)
FROM dws_sale_channel_month GROUP BY stat_month, province;

CREATE TABLE ads_brand_profit_rank (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  stat_month VARCHAR(8) COMMENT '统计月份',
  brand_name VARCHAR(64) COMMENT '品牌',
  total_amount DECIMAL(18,2) COMMENT '销售额',
  total_qty_box INT COMMENT '销量',
  avg_price DECIMAL(12,2) COMMENT '均价',
  profit_rank INT COMMENT '利润排名'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='品牌盈利排行';

INSERT INTO ads_brand_profit_rank
(stat_month,brand_name,total_amount,total_qty_box,avg_price,profit_rank)
SELECT stat_month, brand_name, SUM(total_amount), SUM(total_qty_box),
       ROUND(SUM(total_amount)/SUM(total_qty_box),2),
       ROW_NUMBER() OVER (ORDER BY SUM(total_amount) DESC)
FROM dws_sale_channel_month GROUP BY stat_month, brand_name;

CREATE TABLE ads_region_performance (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  stat_month VARCHAR(8) COMMENT '统计月份',
  region_name VARCHAR(64) COMMENT '产区',
  province VARCHAR(32) COMMENT '省份',
  total_yield_kg DECIMAL(16,2) COMMENT '交售量',
  avg_yield_per_mu DECIMAL(10,2) COMMENT '亩产',
  region_rank INT COMMENT '产区排名',
  performance_level VARCHAR(16) COMMENT '绩效等级'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='产区绩效看板';

INSERT INTO ads_region_performance
(stat_month,region_name,province,total_yield_kg,avg_yield_per_mu,region_rank,performance_level)
SELECT stat_month, region_name, province, total_yield_kg, avg_yield_per_mu,
       ROW_NUMBER() OVER (ORDER BY total_yield_kg DESC),
       CASE WHEN avg_yield_per_mu >= 128 THEN '优秀'
            WHEN avg_yield_per_mu >= 124 THEN '良好'
            ELSE '待提升' END
FROM dws_yly_region_month;

CREATE TABLE ads_quality_alert (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  stat_month VARCHAR(8) COMMENT '统计月份',
  brand_name VARCHAR(64) COMMENT '品牌',
  inspection_type VARCHAR(32) COMMENT '检验类型',
  avg_pass_rate DECIMAL(6,2) COMMENT '平均合格率',
  alert_level VARCHAR(16) COMMENT '预警等级',
  alert_desc VARCHAR(255) COMMENT '预警说明'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='质量预警看板';

INSERT INTO ads_quality_alert
(stat_month,brand_name,inspection_type,avg_pass_rate,alert_level,alert_desc)
SELECT stat_month, brand_name, inspection_type, avg_pass_rate,
       CASE WHEN avg_pass_rate < 93 THEN '红色预警'
            WHEN avg_pass_rate < 96 THEN '黄色预警'
            ELSE '正常' END,
       CASE WHEN avg_pass_rate < 93 THEN '合格率低于 93%，需立即排查工艺参数'
            WHEN avg_pass_rate < 96 THEN '合格率低于 96%，建议关注设备状态'
            ELSE '合格率正常' END
FROM dws_qc_pass_rate_month;

SET FOREIGN_KEY_CHECKS = 1;
