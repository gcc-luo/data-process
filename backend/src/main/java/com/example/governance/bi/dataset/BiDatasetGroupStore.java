package com.example.governance.bi.dataset;

import com.example.governance.bi.dataset.BiDatasetModels.TreeNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Persists BI dataset directory folders and queries the unified folder/dataset tree. */
public class BiDatasetGroupStore {
    private static final int MAX_FOLDER_NAME_LENGTH = 128;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public BiDatasetGroupStore(JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.tx = new TransactionTemplate(Objects.requireNonNull(txManager));
    }

    public List<TreeNode> listTree(String keyword) {
        List<TreeNode> all = jdbc.query(
                "SELECT g.id, g.parent_id, g.name, g.node_type, g.sort_order, d.id, d.mode, "
                        + "COALESCE(d.updated_at, g.updated_at) "
                        + "FROM bi_dataset_groups g "
                        + "LEFT JOIN bi_datasets d ON d.group_id = g.id "
                        + "ORDER BY g.sort_order ASC, g.id ASC",
                (rs, row) -> {
                    Timestamp ts = rs.getTimestamp(8);
                    return new TreeNode(
                            rs.getLong(1),
                            rs.getObject(2, Long.class),
                            rs.getString(3),
                            rs.getString(4),
                            rs.getInt(5),
                            rs.getObject(6, Long.class),
                            rs.getString(7),
                            ts == null ? null : ts.toInstant());
                });
        if (keyword == null || keyword.isBlank()) {
            return List.copyOf(all);
        }
        String needle = keyword.trim().toLowerCase(Locale.ROOT);
        Map<Long, TreeNode> byId = new LinkedHashMap<>();
        for (TreeNode node : all) {
            byId.put(node.id(), node);
        }
        Set<Long> included = new HashSet<>();
        for (TreeNode node : all) {
            if (node.name() != null && node.name().toLowerCase(Locale.ROOT).contains(needle)) {
                Long cur = node.id();
                while (cur != null && included.add(cur)) {
                    TreeNode current = byId.get(cur);
                    cur = current == null ? null : current.parentId();
                }
            }
        }
        return all.stream().filter(node -> included.contains(node.id())).toList();
    }

    public long createFolder(Long parentId, String name, long ownerId) {
        String cleanName = validFolderName(name);
        Long id = tx.execute(status -> {
            if (parentId != null) {
                assertFolderExists(parentId);
            }
            assertSiblingUnique(parentId, cleanName, "FOLDER", null);
            int sortOrder = nextSortOrder(parentId);
            var key = new GeneratedKeyHolder();
            jdbc.update(conn -> {
                var st = conn.prepareStatement(
                        "INSERT INTO bi_dataset_groups(parent_id, name, node_type, sort_order, owner_id) "
                                + "VALUES (?, ?, 'FOLDER', ?, ?)",
                        new String[]{"id"});
                if (parentId == null) {
                    st.setNull(1, Types.BIGINT);
                } else {
                    st.setLong(1, parentId);
                }
                st.setString(2, cleanName);
                st.setInt(3, sortOrder);
                st.setLong(4, ownerId);
                return st;
            }, key);
            Number generated = key.getKey();
            if (generated == null) {
                throw new IllegalStateException("目录 ID 生成失败");
            }
            return generated.longValue();
        });
        return Objects.requireNonNull(id);
    }

    public boolean updateFolder(long id, Long parentId, String name) {
        if (id < 1) {
            throw new IllegalArgumentException("目录 ID 无效");
        }
        String cleanName = validFolderName(name);
        if (parentId != null && parentId == id) {
            throw new IllegalArgumentException("目录不能移动到自身");
        }
        Boolean updated = tx.execute(status -> {
            List<String> types = jdbc.queryForList(
                    "SELECT node_type FROM bi_dataset_groups WHERE id=? FOR UPDATE", String.class, id);
            if (types.isEmpty()) {
                return false;
            }
            if (!"FOLDER".equals(types.get(0))) {
                throw new IllegalArgumentException("指定节点不是目录");
            }
            if (parentId != null) {
                assertFolderExists(parentId);
                if (isDescendant(id, parentId)) {
                    throw new IllegalArgumentException("目录不能移动到自身子目录下");
                }
            }
            assertSiblingUnique(parentId, cleanName, "FOLDER", id);
            return jdbc.update(
                    "UPDATE bi_dataset_groups SET parent_id=?, name=?, updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    parentId, cleanName, id) == 1;
        });
        return Boolean.TRUE.equals(updated);
    }

    public boolean deleteFolder(long id) {
        if (id < 1) {
            throw new IllegalArgumentException("目录 ID 无效");
        }
        Boolean deleted = tx.execute(status -> {
            List<String> types = jdbc.queryForList(
                    "SELECT node_type FROM bi_dataset_groups WHERE id=? FOR UPDATE", String.class, id);
            if (types.isEmpty()) {
                return false;
            }
            if (!"FOLDER".equals(types.get(0))) {
                throw new IllegalArgumentException("指定节点不是目录");
            }
            Integer childCount = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM bi_dataset_groups WHERE parent_id=?", Integer.class, id);
            if (childCount != null && childCount > 0) {
                throw new IllegalStateException("目录非空，请先移除子目录或数据集");
            }
            return jdbc.update("DELETE FROM bi_dataset_groups WHERE id=?", id) == 1;
        });
        return Boolean.TRUE.equals(deleted);
    }

    void assertFolderExists(long folderId) {
        if (folderId < 1) {
            throw new IllegalArgumentException("父目录不存在: " + folderId);
        }
        List<String> types = jdbc.queryForList(
                "SELECT node_type FROM bi_dataset_groups WHERE id=?", String.class, folderId);
        if (types.isEmpty() || !"FOLDER".equals(types.get(0))) {
            throw new IllegalArgumentException("父目录不存在或不是目录: " + folderId);
        }
    }

    void assertSiblingUnique(Long parentId, String name, String nodeType, Long excludeGroupId) {
        StringBuilder sql = new StringBuilder(
                "SELECT COUNT(*) FROM bi_dataset_groups WHERE node_type=? AND LOWER(name)=LOWER(?)");
        List<Object> args = new ArrayList<>();
        args.add(nodeType);
        args.add(name.trim());
        if (parentId == null) {
            sql.append(" AND parent_id IS NULL");
        } else {
            sql.append(" AND parent_id=?");
            args.add(parentId);
        }
        if (excludeGroupId != null) {
            sql.append(" AND id<>?");
            args.add(excludeGroupId);
        }
        Integer count = jdbc.queryForObject(sql.toString(), Integer.class, args.toArray());
        if (count != null && count > 0) {
            String kind = "FOLDER".equals(nodeType) ? "目录" : "数据集";
            throw new IllegalArgumentException("同级目录下已存在同名" + kind + ": " + name.trim());
        }
    }

    int nextSortOrder(Long parentId) {
        Integer max = parentId == null
                ? jdbc.queryForObject("SELECT COALESCE(MAX(sort_order), -1) FROM bi_dataset_groups WHERE parent_id IS NULL", Integer.class)
                : jdbc.queryForObject("SELECT COALESCE(MAX(sort_order), -1) FROM bi_dataset_groups WHERE parent_id=?", Integer.class, parentId);
        return (max == null ? -1 : max) + 1;
    }

    private boolean isDescendant(long ancestorId, long candidateId) {
        Set<Long> visited = new HashSet<>();
        Long cur = candidateId;
        while (cur != null) {
            if (cur == ancestorId) {
                return true;
            }
            if (!visited.add(cur)) {
                return false;
            }
            List<Long> parents = jdbc.query(
                    "SELECT parent_id FROM bi_dataset_groups WHERE id=?",
                    (rs, row) -> rs.getObject(1, Long.class),
                    cur);
            if (parents.isEmpty()) {
                return false;
            }
            cur = parents.get(0);
        }
        return false;
    }

    private static String validFolderName(String name) {
        String clean = name == null ? "" : name.trim();
        if (clean.isEmpty() || clean.length() > MAX_FOLDER_NAME_LENGTH) {
            throw new IllegalArgumentException("目录名称不能为空且不超过 " + MAX_FOLDER_NAME_LENGTH + " 字");
        }
        return clean;
    }
}
