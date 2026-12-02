package fukaisystem.application.business;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collections;
import java.util.Vector;

import javax.servlet.ServletResponse;

import fukaisystem.dto.business.ProductNumber;
import fukaisystem.dto.business.QuotationMaterialsDTO;
import fukaisystem.foundation.ServiceFoundation;

/**
 * 製番に紐づく見積の材料を取得する
 *
 * 製作（製番）に T_見積製作 で紐づく見積をすべて対象に、見積書の各行（T_見積_子）にぶら下がる
 * 材料（T_見積_材料）を返す。仕入先別の注文データを作る CLI（Applications/CLI/quotation-order）が使う。
 * 加工（T_見積_加工）は仕入先を持たないため返さない
 *
 * 製番に該当する製作が無ければ null を返す。紐づく見積が無ければ、見積も材料も空のまま返す
 */
public class GetQuotationMaterials extends ServiceFoundation {

	/**
	 * 仕入先名の組み立て（{@link SetLabel} と同じ）
	 *
	 * 注文画面は仕入先名をこの形で表示し、登録時に入荷通知の仕入先名として送る。
	 * CLI から登録した注文でも同じ名前になるよう、組み立てをそろえる
	 */
	private static final String SUPPLIER_NAME =
		"CASE"
			+ " WHEN h.種別CD = 1 THEN N'㈱'+h.会社名 + CASE WHEN h.支店名 IS NULL THEN N'' ELSE N' ' + h.支店名 END"
			+ " WHEN h.種別CD = 2 THEN h.会社名+N'㈱' + CASE WHEN h.支店名 IS NULL THEN N'' ELSE N' ' + h.支店名 END"
			+ " WHEN h.種別CD = 3 THEN N'㈲'+h.会社名 + CASE WHEN h.支店名 IS NULL THEN N'' ELSE N' ' + h.支店名 END"
			+ " WHEN h.種別CD = 4 THEN h.会社名+N'㈲' + CASE WHEN h.支店名 IS NULL THEN N'' ELSE N' ' + h.支店名 END"
			+ " ELSE h.会社名 END";

	@Override
	public Object access(Connection c, ServletResponse response, Object o) throws IOException, SQLException {
		ProductNumber number = cast(response, o, ProductNumber.class);
		if (number == null) {
			return null;
		}
		String branch = number.getBranch() == null ? "" : number.getBranch();

		int productionID = 0;
		String projectName = null;
		int found = 0;
		try (
			PreparedStatement ps = c.prepareStatement(
				"SELECT 製作親ID, 案件名 FROM T_製作_親"
					+ " WHERE 製作期=? AND 製作番号=? AND ISNULL(製作枝番, N'')=?"
			);
		) {
			ps.setInt(1, number.getPeriod()); // 製作期
			ps.setInt(2, number.getNumber()); // 製作番号
			ps.setString(3, branch); // 製作枝番
			try (ResultSet rs = ps.executeQuery();) {
				while (rs.next()) {
					productionID = rs.getInt("製作親ID");
					projectName = rs.getString("案件名");
					found++;
				}
			}
		}
		if (found == 0) {
			return null;
		}
		if (found > 1) {
			// 製番に一意制約が無いため、どの製作か決められない
			addError(
				"製番 " + number.getPeriod() + "-" + number.getNumber() + (branch.isEmpty() ? "" : "-" + branch)
					+ " の製作が " + found + " 件あります"
			);
			return null;
		}

		// 紐づく見積
		Vector<ProductNumber> quotationNumbers = new Vector<ProductNumber>();
		try (
			PreparedStatement ps = c.prepareStatement(
				"SELECT DISTINCT e.見積期, e.見積番号, ISNULL(e.見積枝番, N'') AS 見積枝番"
					+ " FROM T_見積製作 m INNER JOIN T_見積_親 e ON e.見積親ID=m.見積親ID"
					+ " WHERE m.製作親ID=?"
					+ " ORDER BY e.見積期, e.見積番号, 見積枝番"
			);
		) {
			ps.setInt(1, productionID);
			try (ResultSet rs = ps.executeQuery();) {
				while (rs.next()) {
					quotationNumbers.add(
						new ProductNumber(rs.getInt("見積期"), rs.getInt("見積番号"), rs.getString("見積枝番"))
					);
				}
			}
		}

		// 紐づく見積すべての材料。見積書の行（T_見積_子）にぶら下がるものだけを対象にする
		Vector<Vector<Object>> dataVector = new Vector<Vector<Object>>();
		try (
			PreparedStatement ps = c.prepareStatement(
				"SELECT e.見積期, e.見積番号, ISNULL(e.見積枝番, N'') AS 見積枝番, c.ID AS 見積子ID, c.名称 AS 子名称,"
					+ " m.大分類CD, m.中分類CD, m.小分類CD, m.名称, m.単価, m.数量,"
					+ " ROUND(m.単価*m.数量, 0) AS 原価," // GetSummary と同じ式（見積画面の原価列と同じ値）
					+ " ISNULL(m.仕入先CD, 0) AS 仕入先CD, s.仕入先名"
					+ " FROM T_見積_親 e"
					+ " INNER JOIN T_見積_子 c ON c.見積親ID=e.見積親ID"
					+ " INNER JOIN T_見積_材料 m ON m.見積親ID=c.見積親ID AND m.見積子ID=c.ID"
					// 同じ仕入先CDの法人が複数あっても材料行が増えないよう、JOIN ではなく1件だけ引く
					+ " OUTER APPLY (SELECT TOP 1 " + SUPPLIER_NAME + " AS 仕入先名"
					+ "  FROM M_法人 h WHERE h.仕入先CD=m.仕入先CD AND m.仕入先CD<>0 ORDER BY h.CD) s"
					+ " WHERE e.見積親ID IN (SELECT 見積親ID FROM T_見積製作 WHERE 製作親ID=?)"
					+ " ORDER BY e.見積期, e.見積番号, 見積枝番, c.ID, m.ID"
			);
		) {
			ps.setInt(1, productionID);
			try (ResultSet rs = ps.executeQuery();) {
				while (rs.next()) {
					Vector<Object> record = new Vector<Object>(
						Collections.nCopies(QuotationMaterialsDTO.SIZE, (Object) null)
					);
					record.set(QuotationMaterialsDTO.QUOTATION_NUM1, rs.getInt("見積期"));
					record.set(QuotationMaterialsDTO.QUOTATION_NUM2, rs.getInt("見積番号"));
					record.set(QuotationMaterialsDTO.QUOTATION_NUM3, rs.getString("見積枝番"));
					record.set(QuotationMaterialsDTO.CHILD_ID, rs.getInt("見積子ID"));
					record.set(QuotationMaterialsDTO.CHILD_NAME, rs.getString("子名称"));
					record.set(QuotationMaterialsDTO.COARSE_CATEGORY, rs.getInt("大分類CD"));
					record.set(QuotationMaterialsDTO.MIDDLE_CATEGORY, rs.getInt("中分類CD"));
					record.set(QuotationMaterialsDTO.FINE_CATEGORY, rs.getInt("小分類CD"));
					record.set(QuotationMaterialsDTO.NAME, rs.getString("名称"));
					record.set(QuotationMaterialsDTO.UNIT_PRICE, rs.getInt("単価"));
					record.set(QuotationMaterialsDTO.QUANTITY, rs.getDouble("数量"));
					record.set(QuotationMaterialsDTO.COST, rs.getInt("原価"));
					record.set(QuotationMaterialsDTO.SUPPLIER_ID, rs.getInt("仕入先CD"));
					record.set(QuotationMaterialsDTO.SUPPLIER_NAME, rs.getString("仕入先名"));
					dataVector.add(record);
				}
			}
		}
		return new QuotationMaterialsDTO(productionID, projectName, quotationNumbers, dataVector);
	}
}
