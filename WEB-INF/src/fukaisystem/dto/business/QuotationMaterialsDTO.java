package fukaisystem.dto.business;

import java.io.Serializable;
import java.util.Vector;

/**
 * 製番に紐づく見積の材料（サーブレット business/getQuotationMaterials の戻り値）
 *
 * 仕入先別の注文データを作る CLI（Applications/CLI/quotation-order）が受け取る。
 * Java の直列化で送受信し、serialVersionUID を明示していないため、次の2か所は必ず同じ内容にすること。
 * 構造が食い違うと受信時に InvalidClassException になる
 *
 * <ol>
 * <li>Applications/Servlets/WEB-INF/src/fukaisystem/dto/business/QuotationMaterialsDTO.java</li>
 * <li>Applications/CLI/quotation-order/src/main/java/fukaisystem/dto/business/QuotationMaterialsDTO.java</li>
 * </ol>
 *
 * 材料行（dataVector）の1行は、この中の列位置の定数の順に {@link #SIZE} 個の要素を並べる
 */
public class QuotationMaterialsDTO implements Serializable {

	/** 材料行の列：見積期 */
	public static final int QUOTATION_NUM1 = 0;

	/** 材料行の列：見積番号 */
	public static final int QUOTATION_NUM2 = 1;

	/** 材料行の列：見積枝番（無い場合は空文字） */
	public static final int QUOTATION_NUM3 = 2;

	/** 材料行の列：見積子ID（材料がぶら下がる見積書の行） */
	public static final int CHILD_ID = 3;

	/** 材料行の列：見積書の行の名称 */
	public static final int CHILD_NAME = 4;

	/** 材料行の列：大分類CD */
	public static final int COARSE_CATEGORY = 5;

	/** 材料行の列：中分類CD */
	public static final int MIDDLE_CATEGORY = 6;

	/** 材料行の列：小分類CD */
	public static final int FINE_CATEGORY = 7;

	/** 材料行の列：名称 */
	public static final int NAME = 8;

	/** 材料行の列：単価 */
	public static final int UNIT_PRICE = 9;

	/** 材料行の列：数量（Double。小数を持つことがある） */
	public static final int QUANTITY = 10;

	/** 材料行の列：原価（単価×数量を四捨五入した値。見積画面の原価列と同じ） */
	public static final int COST = 11;

	/** 材料行の列：仕入先CD（未設定は 0） */
	public static final int SUPPLIER_ID = 12;

	/** 材料行の列：仕入先名（法人マスタに無い場合は null） */
	public static final int SUPPLIER_NAME = 13;

	/** 材料行の要素数 */
	public static final int SIZE = 14;

	private Vector<Vector<Object>> dataVector;
	private Vector<ProductNumber> quotationNumbers;
	private String projectName;
	private int productionID;

	/**
	 * 生成する
	 *
	 * @param productionID 製作親ID
	 * @param projectName 製作の案件名
	 * @param quotationNumbers 製番に紐づく見積の番号（見積期・見積番号・見積枝番の昇順）
	 * @param dataVector 材料行（見積番号・見積書の行・材料の順）
	 */
	public QuotationMaterialsDTO(
		int productionID,
		String projectName,
		Vector<ProductNumber> quotationNumbers,
		Vector<Vector<Object>> dataVector
	) {
		this.productionID = productionID;
		this.projectName = projectName;
		this.quotationNumbers = quotationNumbers;
		this.dataVector = dataVector;
	}

	public Vector<Vector<Object>> getDataVector() {
		return dataVector;
	}

	public Vector<ProductNumber> quotationNumbers() {
		return quotationNumbers;
	}

	public String projectName() {
		return projectName;
	}

	public int productionID() {
		return productionID;
	}

}
