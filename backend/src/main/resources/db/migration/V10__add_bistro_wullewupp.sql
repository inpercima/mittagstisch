ALTER TABLE `bistro`
  ADD COLUMN `weekly_menu` BOOLEAN NOT NULL DEFAULT FALSE;

INSERT INTO `bistro` (`name`, `selector`, `url`, `type`, `weekly_menu`) VALUES
('Bistro Wullewupp', 'article:first-of-type figure img', 'https://www.wullewupp.de/', 'IMAGE', TRUE);
